package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Every app on one screen, as on Apple TV: the categories as tabs in a glass capsule across the
 * top, a pill gliding under the one chosen, and its apps five to a row, the size of home's own
 * tiles. It rises from below when Down is pressed past home's last row in the tvOS style. Left and
 * Right pick a category (the apps slide out one way and the next in from the other), Down goes into
 * its apps, the grid glides on a spring to keep the row in focus in view, Up from the top row goes
 * back to the tabs, and Up from the tabs or Back closes it; holding OK on an app opens home's menu
 * for it, holding OK on a tab its category's (rename, move, hide, delete). On HIGH a soft light in the colour of the app in focus follows it across the glass.
 */
final class AllApps extends FrameLayout {
    interface Host {
        Backdrop backdrop();

        void launch(AppRepo.App a, View from);

        /** OK held on an app: home's menu for it, over the screen. */
        void hold(AppRepo.App a, Card from);

        /** OK held on a tab: home's menu for that category, over the screen. */
        void edit(Tab tab, View from);

        /** Up from the tabs: home asked to close the screen. */
        void close();

        /** Each frame of the screen's way in and out, 0 (gone) to 1 (in place): home sinks beneath it on the same clock. */
        void depth(float p);

        /** Search key or keyboard letter inside All Apps: hand off straight to Find. */
        default void search(String typed) {
        }

        /** Multi-select batch action: add selected packages to a folder. */
        default void batchFolder(List<String> pkgs) { }

        /** Multi-select batch action: pin or unpin selected packages on the dock. */
        default void batchDock(List<String> pkgs) { }

        /** Multi-select batch action: hide selected packages from home and All Apps. */
        default void batchHide(List<String> pkgs) { }

        /** Multi-select batch mode ended (Done or Back). */
        default void batchEnded() { }
    }

    /** A category and its apps, in home's order. */
    static final class Tab {
        final String id, title;
        final List<AppRepo.App> apps;

        Tab(String id, String title, List<AppRepo.App> apps) {
            this.id = id;
            this.title = title;
            this.apps = apps;
        }
    }

    /** Home's own tile size, five to a row: the same apps look the same on both screens. */
    static final int COLS = 5, W = 148, H = 84, GAP = 28, ROW_GAP = 18;
    /** dp: room above the first row for its tile in focus to grow. */
    static final int TOP = 22;
    /** The apps on show slide out over this, the next tab's in over IN_MS. */
    static final int OUT_MS = 110, IN_MS = 280;
    /** LOW: how long the screen takes to rise (HIGH rides the spring). */
    static final int LOW_OPEN = 300;
    /** Opening: each row comes this many ms after the one above, the first this many rows. */
    static final int ROW_STAGGER = 55, STAGGERED_ROWS = 4;
    /** Closing: the screen falls away over this, quickest as it goes, while home rises back under it. */
    static final int CLOSE_MS = 230;
    /** HIGH, a tab's apps sliding in: each row after the first trails it by this many dp and ms more, so the first row leads. */
    static final float ROW_TRAIL = 12;
    static final int ROW_TRAIL_MS = 40;

    private final Activity act;
    private final Host host;
    /** The tabs in their capsule, the pill drawn beneath them. */
    private final TabStrip tabRow;
    /** Clips the viewport and carries static smoked-obsidian edge feathers above the gliding grid. */
    private final FrameLayout viewportBox;
    /** The apps' window under the tabs: the grid glides inside it, clipped by {@link #viewportBox}. */
    private final FrameLayout viewport;
    private final HomeActivity.Shade topFeather, bottomFeather;
    private final int touchSlop;
    private float touchDownY, touchLastY;
    private boolean dragging;
    /** HIGH: the light behind the app in focus, made the first time it's wanted; null until then. */
    private Glow glow;
    private final GlassFrame.Way way;
    private final GlassFrame.Hold hold;
    private final Runnable gone;
    /** The tiles' pictures, painted one at a time behind the screen, top rows first: opening never waits on them. */
    private final ExecutorService painter = Compat.background("all-apps", android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
    private final Map<String, Grid> grids = new HashMap<>();
    private List<Tab> tabs = new ArrayList<>();
    private final java.util.concurrent.atomic.AtomicInteger paintGen = new java.util.concurrent.atomic.AtomicInteger();
    private boolean shown;
    /** The tab whose apps are on show (or sliding in). */
    int current = -1;
    /** The grid in the window, and the next one while the last slides out. */
    private Grid installed, incoming;
    private int incomingDir;
    /** How far the grid has glided up, in px (its value). */
    private final Spring.Glide glide;
    /** The grid glides as long as home's own page does. */
    static final long GLIDE_MS = 450;
    private boolean batchMode;
    private final LinkedHashSet<String> batchSelected = new LinkedHashSet<>();
    private BatchBar batchBar;

    /** A category's apps laid out once, kept while the screen is open: going back to a tab costs nothing. */
    private static final class Grid {
        final LinearLayout view;
        final Card[] cards;
        final TextView tabUp;

        Grid(LinearLayout view, Card[] cards, TextView tabUp) {
            this.view = view;
            this.cards = cards;
            this.tabUp = tabUp;
        }
    }

    AllApps(Activity a, Host h) {
        super(a);
        act = a;
        host = h;
        setVisibility(GONE);
        // softer glass than a sheet's: the photograph still reads through it. Its own darkness is all
        // the shade it has: a second full-screen layer over it was drawn again with every frame, and
        // a 1 GB TV's GPU paid for each one
        GlassFrame veil = new GlassFrame(a, h.backdrop(), 0, 0.56f);
        veil.edgeLight = false;
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(0, Ui.dp(Ui.TEXT_SAFE_Y + 4), 0, 0);
        tabRow = new TabStrip(a, 15, 20, 8, new TabStrip.Listener() {
            @Override
            public void pick(int k) {
                show(k, true);
            }

            @Override
            public void hold(int k, View tab) {
                if (k >= 0 && k < tabs.size()) host.edit(tabs.get(k), tab);
            }
        });
        col.addView(tabRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        touchSlop = android.view.ViewConfiguration.get(a).getScaledTouchSlop();
        viewportBox = new FrameLayout(a);
        viewport = new FrameLayout(a) {
            /** The grid at its whole height, not cut to the window's: rows below glide into view whole. */
            @Override
            protected void measureChildWithMargins(View child, int ws, int wUsed, int hs, int hUsed) {
                MarginLayoutParams l = (MarginLayoutParams) child.getLayoutParams();
                if (l.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    super.measureChildWithMargins(child, ws, wUsed, hs, hUsed);
                    return;
                }
                child.measure(getChildMeasureSpec(ws, getPaddingLeft() + getPaddingRight() + l.leftMargin + l.rightMargin + wUsed, l.width),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            }

            @Override
            public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
                if (!shown || installed == null) return false;
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        touchDownY = touchLastY = ev.getY();
                        dragging = false;
                        break;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (!dragging && Math.abs(ev.getY() - touchDownY) > touchSlop) {
                            dragging = true;
                            touchLastY = ev.getY();
                            return true;
                        }
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        break;
                    default:
                        break;
                }
                return super.onInterceptTouchEvent(ev);
            }

            @Override
            public boolean onTouchEvent(android.view.MotionEvent ev) {
                if (!shown || installed == null) return false;
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        touchDownY = touchLastY = ev.getY();
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float y = ev.getY();
                        if (!dragging && Math.abs(y - touchDownY) > touchSlop) dragging = true;
                        if (dragging) {
                            float dy = touchLastY - y;
                            touchLastY = y;
                            glide.jump(Ui.clamp(glide.value() + dy, 0f, maxScroll()));
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        return true;
                    default:
                        return super.onTouchEvent(ev);
                }
            }
        };
        // Android clips a view to its own bounds where its parent clips its children: a window that
        // clipped would cut the grid at its edges, and a tile in focus at either side with it. The
        // wrapper clips the window instead, at the window's bounds: the whole width, under the tabs
        viewport.setClipChildren(false);
        viewportBox.addView(viewport, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        topFeather = new HomeActivity.Shade(a, 0xCC0A0C10, 0x000A0C10);
        bottomFeather = new HomeActivity.Shade(a, 0x000A0C10, 0xCC0A0C10);
        int fv = Ui.light ? GONE : VISIBLE;
        topFeather.setVisibility(fv);
        bottomFeather.setVisibility(fv);
        viewportBox.addView(topFeather, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(20), Gravity.TOP));
        viewportBox.addView(bottomFeather, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(32), Gravity.BOTTOM));
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        vl.topMargin = Ui.dp(10);
        col.addView(viewportBox, vl);
        addView(col, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        glide = new Spring.Glide(Spring.smooth(), GLIDE_MS, 1f, 0f, v -> {
            if (installed != null) installed.view.setTranslationY(Ui.dpf(TOP) - v);
        });
        // up from below, growing out of a touch smaller: on the spring on HIGH, eased on LOW
        way = new GlassFrame.Way(col, p -> {
            setAlpha(Ui.clamp(p, 0f, 1f));
            h.depth(Ui.clamp(p, 0f, 1f));
            col.setTranslationY(Ui.reduceMotion ? 0f : Ui.dpf(Ui.light ? 40 : 56) * (1f - p));
            float s = Ui.reduceMotion ? 1f : 0.94f + 0.06f * p;
            col.setScaleX(s);
            col.setScaleY(s);
        });
        hold = new GlassFrame.Hold(this, () -> {
            if (!focusApps() && tabRow.size() > 0) tabRow.tab(0).requestFocus();
        });
        gone = () -> {
            if (shown) return;
            setVisibility(GONE);
            viewport.removeAllViews();
            installed = incoming = null;
            // keep the opening tab's painted tiles so reopening is instant, while on Light / tight-RAM
            // TVs other visited category grids let go of their card bitmaps straight away
            if (Ui.light || Perf.tightRam(getContext())) trimOthers();
            if (glow != null) glow.off(false);
        };
    }

    boolean isOpen() {
        return shown;
    }

    /** Home is going for good: pictures still queued are dropped. */
    void release() {
        painter.shutdown();
    }

    /** Releases cached category grids other than the opening tab when closed on Light / tight-RAM TVs. */
    private void trimOthers() {
        if (shown || grids.size() <= 1) return;
        String keep = !tabs.isEmpty() ? tabs.get(0).id : null;
        java.util.Iterator<Map.Entry<String, Grid>> it = grids.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Grid> e = it.next();
            if (e.getKey().equals(keep)) continue;
            for (Card c : e.getValue().cards) c.release();
            it.remove();
        }
    }

    /** Releases cached category grids and their card bitmaps when closed and memory is trimmed. */
    void trim() {
        if (shown) return;
        paintGen.incrementAndGet();
        viewport.animate().cancel();
        viewport.removeAllViews();
        for (Grid g : grids.values()) {
            for (Card c : g.cards) c.release();
        }
        grids.clear();
        installed = incoming = null;
        current = -1;
    }

    @Override
    protected void onDetachedFromWindow() {
        paintGen.incrementAndGet();
        way.jump(0f);
        glide.stop();
        hold.stop();
        viewport.animate().cancel();
        if (installed != null) restRows(installed);
        super.onDetachedFromWindow();
    }

    /** Its fades go straight onto the glass and the tiles: no full-screen offscreen pass each frame. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    /**
     * Opens on the first tab, or makes it again in place (an app came or went), on the same tab
     * where it's still there.
     */
    void open(List<Tab> list) {
        boolean again = shown;
        String was = again && current >= 0 && current < tabs.size() ? tabs.get(current).id : null;
        shown = true;
        int fv = Ui.light ? GONE : VISIBLE;
        topFeather.setVisibility(fv);
        bottomFeather.setVisibility(fv);
        // the same apps and visual look as last time: each tab's grid (and its tabs) as it was
        String look = appearanceKey();
        boolean same = !again && same(tabs, list) && !grids.isEmpty() && look.equals(cachedLook);
        cachedLook = look;
        tabs = list;
        if (!same) {
            for (Grid g : grids.values()) {
                for (Card c : g.cards) c.release();
            }
            grids.clear();
        }
        viewport.animate().cancel();
        viewport.removeAllViews();
        installed = incoming = null;
        tabRow.live(true);
        current = -1;
        if (!same) buildTabs();
        int at = 0;
        for (int i = 0; was != null && i < tabs.size(); i++) if (tabs.get(i).id.equals(was)) at = i;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(VISIBLE);
        if (tabs.isEmpty()) return;
        show(at, false);
        if (again) {
            if ((!hasFocus() || findFocus() == this) && !focusApps() && current >= 0 && current < tabRow.size()) {
                tabRow.tab(current).requestFocus();
            }
            return;
        }
        // the rows' stagger moves things inside the layer the rising panel is on (HIGH), so that
        // layer is drawn again every frame: only a TV with the GPU for it; LOW has no layer to spoil
        if (!Ui.reduceMotion && (Ui.light || rich())) rowsIn(installed);
        way.in(Ui.light ? Ui.LOW_SHEET_IN : LOW_OPEN, null);
        hold.start();
        String title = act.getString(R.string.cat_all_apps);
        setContentDescription(title);
        announceForAccessibility(title);
    }

    private String cachedLook = "";

    private String appearanceKey() {
        return Prefs.tileStyle(act) + "|" + Prefs.tvos(act) + "|" + Prefs.lightHomeGlass(act)
                + "|" + Ui.light + "|" + Ui.highContrast + "|" + Profiles.current(act);
    }

    /** The same tabs with the same apps (the very same entries), in the same order. */
    private static boolean same(List<Tab> a, List<Tab> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Tab x = a.get(i), y = b.get(i);
            if (!x.id.equals(y.id) || !x.title.equals(y.title) || x.apps.size() != y.apps.size()) return false;
            for (int j = 0; j < x.apps.size(); j++) if (x.apps.get(j) != y.apps.get(j)) return false;
        }
        return true;
    }

    void close() {
        if (!shown) {
            if (batchMode) endBatch(false);
            return;
        }
        shown = false;
        paintGen.incrementAndGet();
        if (batchMode) endBatch(false);
        tabRow.live(false);
        hold.stop();
        glide.stop();
        viewport.animate().cancel();
        incoming = null;
        if (glow != null) glow.off(true);
        // fading out, its tiles take no focus
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        // LOW has no layer: the glass repaints each frame it fades, so it keeps the short way out
        way.out(gone, Ui.light ? Ui.CLOSE : CLOSE_MS, Ui.EASE_ACCEL);
    }

    /** Enters multi-select batch organize mode with {@code initialPkg} pre-selected (if non-null). */
    void startBatch(String initialPkg) {
        batchMode = true;
        batchSelected.clear();
        if (initialPkg != null && !initialPkg.isEmpty()) batchSelected.add(initialPkg);
        if (batchBar == null) {
            batchBar = new BatchBar(act, host.backdrop(), new BatchBar.Listener() {
                @Override
                public void toFolder() {
                    if (!batchSelected.isEmpty()) host.batchFolder(batchSelected());
                }

                @Override
                public void pinDock() {
                    if (!batchSelected.isEmpty()) host.batchDock(batchSelected());
                }

                @Override
                public void hideSelected() {
                    if (!batchSelected.isEmpty()) host.batchHide(batchSelected());
                }

                @Override
                public void done() {
                    endBatch();
                }
            });
            addView(batchBar, BatchBar.barParams());
        }
        boolean tabsFocused = tabRow.focused() >= 0;
        tabRow.setAlpha(0.25f);
        tabRow.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        syncBatchUi();
        batchBar.show(batchSelected.size());
        batchBar.setNextFocusDownId(installed != null && installed.cards.length > 0 ? installed.cards[0].getId() : View.NO_ID);
        if (shown && (tabsFocused || findFocus() == null)) {
            if (!focusCardByPkg(initialPkg) && !focusApps()) batchBar.focusFirst();
        }
        announceForAccessibility(act.getString(R.string.n_selected, batchSelected.size()));
    }

    boolean isBatchMode() {
        return batchMode;
    }

    void toggleBatch(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        boolean on;
        if (batchSelected.contains(pkg)) {
            batchSelected.remove(pkg);
            on = false;
        } else {
            batchSelected.add(pkg);
            on = true;
        }
        if (batchBar != null) batchBar.setCount(batchSelected.size());
        updateBadge(pkg, on);
        announceForAccessibility(act.getString(R.string.n_selected, batchSelected.size()));
    }

    List<String> batchSelected() {
        return new ArrayList<>(batchSelected);
    }

    void endBatch() {
        endBatch(true);
    }

    private void endBatch(boolean restoreFocus) {
        if (!batchMode) return;
        boolean barFocused = batchBar != null && batchBar.hasFocus();
        batchMode = false;
        batchSelected.clear();
        if (batchBar != null) batchBar.hide();
        tabRow.setAlpha(1f);
        tabRow.setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        syncBatchUi();
        if (restoreFocus && shown && barFocused) {
            if (!focusApps() && current >= 0 && current < tabRow.size()) tabRow.tab(current).requestFocus();
        }
        host.batchEnded();
    }

    /** Back exits batch mode before closing All Apps; returns true if handled. */
    boolean back() {
        if (!batchMode) return false;
        endBatch();
        return true;
    }

    private void syncBatchUi() {
        for (Grid g : grids.values()) syncGridBatch(g);
        if (installed != null && !grids.containsValue(installed)) syncGridBatch(installed);
    }

    private void syncGridBatch(Grid g) {
        if (g == null) return;
        int topUpId = batchMode && batchBar != null ? batchBar.firstId() : g.tabUp.getId();
        for (int i = 0; i < g.cards.length; i++) {
            Card c = g.cards[i];
            if (i < COLS) c.setNextFocusUpId(topUpId);
            if (c.getParent() instanceof Cell) {
                AppRepo.App app = c.getTag() instanceof AppRepo.App ? (AppRepo.App) c.getTag() : null;
                ((Cell) c.getParent()).setSelectedBadge(batchMode && app != null && batchSelected.contains(app.pkg));
            }
        }
    }

    private void updateBadge(String pkg, boolean on) {
        for (Grid g : grids.values()) updateGridBadge(g, pkg, on);
        if (installed != null && !grids.containsValue(installed)) updateGridBadge(installed, pkg, on);
    }

    private static void updateGridBadge(Grid g, String pkg, boolean on) {
        if (g == null) return;
        for (Card c : g.cards) {
            if (c.getTag() instanceof AppRepo.App && pkg.equals(((AppRepo.App) c.getTag()).pkg) && c.getParent() instanceof Cell) {
                ((Cell) c.getParent()).setSelectedBadge(on);
            }
        }
    }

    private boolean focusCardByPkg(String pkg) {
        if (pkg == null || installed == null) return false;
        for (Card c : installed.cards) {
            if (c.getTag() instanceof AppRepo.App && pkg.equals(((AppRepo.App) c.getTag()).pkg)) return c.requestFocus();
        }
        return false;
    }

    private void buildTabs() {
        List<String> titles = new ArrayList<>();
        for (Tab t : tabs) titles.add(t.title);
        tabRow.set(titles);
    }

    /** The first app on show takes the focus; false when there's none. */
    private boolean focusApps() {
        settle();
        return installed != null && installed.cards.length > 0 && installed.cards[0].requestFocus();
    }

    /**
     * Tab {@code k}'s apps on show. Animated, the apps on show slide out toward the side it lies on
     * and its own slide in from the other (LOW: in at once, sliding the last bit of the way); at once
     * otherwise (opening, made again).
     */
    private void show(int k, boolean animate) {
        if (k < 0 || k >= tabs.size() || k == current) return;
        int dir = Integer.signum(k - current);
        current = k;
        Grid g = grid(k);
        if (g == null) return;
        tabRow.choose(k, animate);
        viewport.animate().cancel();
        if (!animate || installed == null || Ui.reduceMotion) {
            incoming = null;
            viewport.setAlpha(1f);
            viewport.setTranslationX(0f);
            install(g);
            return;
        }
        incoming = g;
        incomingDir = dir;
        if (!rich()) {
            settle();
            return;
        }
        android.view.ViewPropertyAnimator out = viewport.animate().alpha(0f).translationX(-Ui.dpf(24) * dir).setStartDelay(0)
                .setDuration(OUT_MS).setInterpolator(Ui.EASE_STANDARD).withEndAction(this::settle);
        if (Ui.canLayer(viewport)) out.withLayer();
        out.start();
    }

    /**
     * The grid sliding in lands now: its slide-out cut short where something needs its apps at once.
     * A TV with the GPU for it fades it in on a layer; others only move it (a layer the size of the
     * window, drawn again as each tile's picture lands, cost a weak GPU its frames).
     */
    private void settle() {
        if (!shown) return;
        Grid g = incoming;
        if (g == null) return;
        incoming = null;
        viewport.animate().cancel();
        install(g);
        if (Ui.reduceMotion) {
            viewport.setAlpha(1f);
            viewport.setTranslationX(0f);
            return;
        }
        viewport.setTranslationX(Ui.dpf(36) * incomingDir);
        android.view.ViewPropertyAnimator in = viewport.animate().translationX(0f).setStartDelay(0).setDuration(IN_MS).setInterpolator(Ui.EASE_DECEL);
        if (rich()) {
            viewport.setAlpha(0f);
            in.alpha(1f);
            boolean staggerRows = g.view.getChildCount() > 1;
            if (!staggerRows && Ui.canLayer(viewport)) in.withLayer();
            for (int r = 1; r < Math.min(STAGGERED_ROWS, g.view.getChildCount()); r++) {
                View row = g.view.getChildAt(r);
                row.setTranslationX(Ui.dpf(ROW_TRAIL) * r * incomingDir);
                row.animate().translationX(0f).setStartDelay(0).setDuration(IN_MS + (long) ROW_TRAIL_MS * r).setInterpolator(Ui.EASE_DECEL).start();
            }
        }
        in.start();
    }

    /** {@code g} in the window, from its top. */
    private void install(Grid g) {
        viewport.removeAllViews();
        restRows(g);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(Ui.dp(COLS * W + (COLS - 1) * GAP), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL);
        viewport.addView(g.view, l);
        installed = g;
        if (batchMode && batchBar != null) {
            batchBar.setNextFocusDownId(g.cards.length > 0 ? g.cards[0].getId() : View.NO_ID);
            syncGridBatch(g);
        }
        // its sink puts the grid at its top
        glide.jump(0f);
        paint(g.cards);
    }

    private Grid grid(int k) {
        if (k < 0 || k >= tabs.size() || k >= tabRow.size()) return null;
        Tab tab = tabs.get(k);
        Grid g = grids.get(tab.id);
        if (g == null) {
            g = build(tab, tabRow.tab(k));
            grids.put(tab.id, g);
        }
        return g;
    }

    private Grid build(Tab tab, TextView up) {
        LinearLayout grid = new LinearLayout(act);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        int n = tab.apps.size();
        Card[] cards = new Card[n];
        String style = Prefs.tileStyle(act);
        boolean tvos = Prefs.tvos(act) || style.equals("tvos"), glass = style.equals("glass"), rich = rich();
        LinearLayout row = null;
        for (int i = 0; i < n; i++) {
            if (i % COLS == 0) {
                row = new LinearLayout(act);
                row.setClipChildren(false);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rl.topMargin = Ui.dp(ROW_GAP);
                grid.addView(row, rl);
            }
            final AppRepo.App a = tab.apps.get(i);
            // home's own tile: the name only under the app in focus, riding down as it grows, as on Apple TV
            Cell cell = new Cell(act, Tiles.forStyle(a, style), a.color, a.label, a.pkg, W, H);
            cell.setNameMode("focus", false);
            if (batchMode && batchSelected.contains(a.pkg)) cell.setSelectedBadge(true);
            final Card card = cell.card;
            card.setId(View.generateViewId());
            card.setTag(a);
            if (glass && a.art == null) {
                card.glass = host.backdrop();
                card.setLightHomeGlass(Prefs.lightHomeGlass(act));
            }
            // as on home: every look but glass covers the tile, so LOW paints it in 16 bits
            card.opaque = card.glass == null && (a.art == null || !a.art.hasAlpha());
            card.deferred = true;
            card.tvos = tvos;
            // the slow tilt keeps the screen drawing for seconds after each move: not on a low-end TV,
            // even with HIGH chosen by hand
            card.sway = rich;
            // grows no further than halfway into the gap: never over its neighbours
            card.setGrowRoom(GAP / 2f);
            card.onClick = () -> {
                if (batchMode) toggleBatch(a.pkg);
                else host.launch(a, card);
            };
            card.onLongClick = () -> {
                if (batchMode) toggleBatch(a.pkg);
                else host.hold(a, card);
            };
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % COLS > 0) cl.leftMargin = Ui.dp(GAP);
            row.addView(cell, cl);
            cards[i] = card;
        }
        int topUpId = batchMode && batchBar != null ? batchBar.firstId() : up.getId();
        for (int i = 0; i < n; i++) {
            Card c = cards[i];
            int self = c.getId();
            c.setNextFocusLeftId(i % COLS == 0 ? self : cards[i - 1].getId());
            c.setNextFocusRightId(i % COLS == COLS - 1 || i == n - 1 ? self : cards[i + 1].getId());
            c.setNextFocusUpId(i < COLS ? topUpId : cards[i - COLS].getId());
            // the row below is short: down to its last app; the last row: nowhere
            c.setNextFocusDownId(i + COLS >= n ? (i / COLS < (n - 1) / COLS ? cards[n - 1].getId() : self) : cards[i + COLS].getId());
        }
        return new Grid(grid, cards, up);
    }

    /**
     * The picture of each card that wants one (new, or let go while away) painted on the painter
     * thread in grid order (top rows first), then handed over here.
     */
    private void paint(Card[] cards) {
        final int gen = paintGen.incrementAndGet();
        for (final Card card : cards) {
            final int[] size = card.size();
            if (size == null || !card.wantsArt()) continue;
            final Tiles.Painter p = card.painter();
            final float res = card.res;
            final boolean opaque = card.opaque;
            painter.execute(() -> {
                if (paintGen.get() != gen) return;
                Bitmap b = null;
                try {
                    b = Card.paintBehind(p, size[0], size[1], res, opaque);
                } catch (RuntimeException e) {
                    Trouble.caught("painting an All Apps tile", e);
                }
                final Bitmap out = b;
                post(() -> {
                    if (paintGen.get() != gen || card.painter() != p || !card.wantsArt()) {
                        if (out != null && !out.isRecycled()) out.recycle();
                        return;
                    }
                    if (out != null) card.take(out);
                    else card.starve();
                });
            });
        }
    }

    /** The rows the opening rise and a tab's slide move, at rest: a cached grid left mid-move comes back as itself. */
    private static void restRows(Grid g) {
        for (int r = 0; r < Math.min(STAGGERED_ROWS, g.view.getChildCount()); r++) {
            View row = g.view.getChildAt(r);
            row.animate().cancel();
            row.setTranslationX(0f);
            row.setTranslationY(0f);
        }
    }

    /**
     * Opening: the first rows rise in one after another, by position only. The panel's own fade
     * carries them, so no layer is drawn inside the one the rising panel is on.
     */
    private static void rowsIn(Grid g) {
        long step = Ui.light ? 16L : ROW_STAGGER;
        long base = Ui.light ? 0L : 50L;
        long dur = Ui.light ? Ui.LOW_FOCUS_IN : 320L;
        for (int r = 0; r < Math.min(STAGGERED_ROWS, g.view.getChildCount()); r++) {
            View row = g.view.getChildAt(r);
            row.setTranslationY(Ui.dpf(28));
            row.animate().translationY(0f).setStartDelay(base + r * step).setDuration(dur).setInterpolator(Ui.EASE_DECEL).start();
        }
    }

    /** The distance from one row's top to the next, in px: the tile, the name's room under it, the gap. */
    private float pitch() {
        View row = installed != null && installed.view.getChildCount() > 0 ? installed.view.getChildAt(0) : null;
        float tall = row != null && row.getHeight() > 0 ? row.getHeight() : Ui.dp(H + 30);
        return tall + Ui.dp(ROW_GAP);
    }

    /**
     * The grid glides to keep row {@code r} in view as on Apple TV: the first two rows from the top,
     * after that the row in focus always second from the top, the one above it whole above it. It
     * doesn't stop short at the last row: a stop short left a sliver of a row under the tabs.
     */
    private float maxScroll() {
        if (installed == null) return 0f;
        int rows = (installed.cards.length + COLS - 1) / COLS;
        if (rows <= 1) return 0f;
        float contentH = Ui.dpf(TOP) + rows * pitch();
        float vpH = viewport.getHeight();
        if (vpH <= 0f) return Math.max(0f, (rows - 1) * pitch());
        return Math.max(0f, contentH - vpH + Ui.dpf(24));
    }

    private void scrollToRow(int r) {
        float to = Math.max(0f, (r - 1) * pitch());
        if (to == glide.target()) return;
        if (Ui.reduceMotion) glide.jump(to);
        else glide.to(to, Ui.scrollFloorMs(viewport, Math.abs(to - glide.value()), true));
    }

    @Override
    public boolean onGenericMotionEvent(android.view.MotionEvent ev) {
        if (shown && installed != null
                && (ev.getSource() & android.view.InputDevice.SOURCE_CLASS_POINTER) != 0
                && ev.getAction() == android.view.MotionEvent.ACTION_SCROLL) {
            float v = ev.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
            if (v != 0f) {
                float to = Ui.clamp(glide.target() - v * pitch() * 0.85f, 0f, maxScroll());
                if (Ui.reduceMotion) glide.jump(to);
                else glide.to(to, Ui.scrollFloorMs(viewport, Math.abs(to - glide.value()), true));
                return true;
            }
        }
        return super.onGenericMotionEvent(ev);
    }

    /** Focus has moved inside: the grid glides to the app's row, and on HIGH the light follows it there. */
    @Override
    public void requestChildFocus(View child, View focused) {
        super.requestChildFocus(child, focused);
        if (installed == null || !(focused instanceof Card)) return;
        Card[] cards = installed.cards;
        for (int i = 0; i < cards.length; i++) {
            if (cards[i] != focused) continue;
            scrollToRow(i / COLS);
            light(i, ((AppRepo.App) focused.getTag()).color);
            return;
        }
    }

    /**
     * HIGH on a TV with the hardware for it: the light glides to app {@code i}'s tile, where it will
     * be once the grid has glided there, worked out from the layout (not from where things are
     * mid-slide or mid-rise). The tier is read now, as it can change while home runs. LOW, and HIGH
     * chosen by hand on a low-end TV, have no light: a wide gradient filled with every frame is the
     * fill a weak GPU can't spare.
     */
    private void light(int i, int color) {
        if (!rich()) {
            if (glow != null) glow.off(false);
            return;
        }
        if (glow == null) {
            glow = new Glow(act);
            // over the glass, under the tabs and the apps
            addView(glow, 1, new LayoutParams(Math.round(2 * Glow.R), Math.round(2 * Glow.R)));
        }
        float gridW = Ui.dp(COLS * W + (COLS - 1) * GAP);
        float x = viewportBox.getLeft() + viewport.getLeft() + (viewport.getWidth() - gridW) / 2f + (i % COLS) * Ui.dpf(W + GAP) + Ui.dpf(W) / 2f;
        float y = viewportBox.getTop() + viewport.getTop() + Ui.dpf(TOP) - glide.target() + (i / COLS) * pitch() + Ui.dpf(H) / 2f;
        glow.to(x, y, color);
    }

    /**
     * The richest motion (the light, the sway, faded slides, rows rising inside the panel's layer)
     * only on a TV with the hardware for it: HIGH, and not a low-end TV with HIGH chosen by hand.
     * Read each time, as the tier can change while home runs.
     */
    private boolean rich() {
        return rich(act);
    }

    /** The same test for anything else on screen that moves this way (home's own tabs). */
    static boolean rich(Context c) {
        return !Ui.light && !Perf.lowEnd(c);
    }

    /** The category on show, or null before any is. */
    String currentId() {
        return current >= 0 && current < tabs.size() ? tabs.get(current).id : null;
    }

    /** The tab for category {@code id} takes the focus, or the one on show when that category is gone. */
    void focusTab(String id) {
        for (int i = 0; i < tabs.size() && i < tabRow.size(); i++) {
            if (tabs.get(i).id.equals(id)) {
                tabRow.tab(i).requestFocus();
                return;
            }
        }
        if (current >= 0 && current < tabRow.size()) tabRow.tab(current).requestFocus();
    }

    /**
     * Category shoulder hops, row-jump keys and search handoff: routed straight from HomeActivity too
     * so they work even when a pointer / touch-mode device hasn't placed focus inside a child yet.
     */
    boolean handleKey(KeyEvent e) {
        if (!shown || e.getAction() != KeyEvent.ACTION_DOWN) return false;
        int code = e.getKeyCode();
        boolean first = e.getRepeatCount() == 0;
        if (first && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) && tabs.size() > 1) {
            int base = current >= 0 && current < tabs.size() ? current : 0;
            int to = Math.max(0, Math.min(tabs.size() - 1, base + (code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1)));
            if (to != current) {
                boolean onTabs = tabRow.focused() >= 0;
                show(to, true);
                if (onTabs && to < tabRow.size()) tabRow.tab(to).requestFocus();
                else focusApps();
            }
            return true;
        }
        if (first && (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN
                || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN)) {
            boolean up = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP;
            settle();
            if (tabRow.focused() >= 0) {
                if (!up) focusApps();
                return true;
            }
            if (installed != null && installed.cards.length > 0) {
                View f = findFocus();
                int at = 0;
                for (int i = 0; i < installed.cards.length; i++) if (installed.cards[i] == f) at = i;
                if (up && at < COLS && current >= 0 && current < tabRow.size()) {
                    tabRow.tab(current).requestFocus();
                } else {
                    int step = COLS * 2;
                    int to = Math.max(0, Math.min(installed.cards.length - 1, at + (up ? -step : step)));
                    installed.cards[to].requestFocus();
                }
                return true;
            }
        }
        if (first && code == KeyEvent.KEYCODE_SEARCH) {
            host.search("");
            return true;
        }
        if (first && code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            int ch = e.getUnicodeChar();
            host.search(ch > 0 ? String.valueOf((char) ch) : "");
            return true;
        }
        return false;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (shown && batchMode && e.getAction() == KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_UP && installed != null && batchBar != null) {
                View f = findFocus();
                if (f instanceof Card) {
                    int topCount = Math.min(COLS, installed.cards.length);
                    for (int i = 0; i < topCount; i++) {
                        if (installed.cards[i] == f) {
                            batchBar.focusFirst();
                            return true;
                        }
                    }
                }
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && batchBar != null && batchBar.hasFocus()) {
                focusApps();
                return true;
            }
        }
        if (shown && !batchMode && e.getAction() == KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode();
            boolean first = e.getRepeatCount() == 0;
            if (tabRow.focused() >= 0) {
                if (code == KeyEvent.KEYCODE_DPAD_UP) {
                    // above the tabs there's only home again; a held key doesn't carry out of the screen
                    if (first) host.close();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    // Down on a tab picked a moment ago: its apps come in now, and the focus goes to them
                    tabRow.pickNow();
                    focusApps();
                    return true;
                }
            }
            if (handleKey(e)) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        return hold.down(code) || super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        return hold.up(code) || super.onKeyUp(code, e);
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (!gained) hold.stop();
    }

    /**
     * HIGH: a wide soft light in the colour of the app in focus, behind the grid, gliding after it
     * as focus moves, as Apple TV tints its glass from what's chosen. One white light at its own
     * size, drawn once and tinted by a filter; the springs move the view itself, so nothing else on
     * screen is drawn again as it glides.
     */
    static final class Glow extends View {
        static final float R = Ui.dpf(340);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Spring.Mover x, y;
        private int color;
        private boolean on;

        Glow(Context c) {
            super(c);
            setAlpha(0f);
            paint.setShader(new RadialGradient(R, R, R, new int[]{0x52FFFFFF, 0x1FFFFFFF, 0x00FFFFFF}, new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));
            x = new Spring.Mover(Spring.smooth(), 0.5f, 0f, v -> setTranslationX(v - R));
            y = new Spring.Mover(Spring.smooth(), 0.5f, 0f, v -> setTranslationY(v - R));
        }

        void to(float cx, float cy, int c) {
            if (on) {
                x.to(cx);
                y.to(cy);
            } else {
                on = true;
                x.jump(cx);
                y.jump(cy);
                setTranslationX(cx - R);
                setTranslationY(cy - R);
                animate().alpha(1f).setStartDelay(120).setDuration(420).setInterpolator(Ui.EASE_DECEL).start();
            }
            if (c != color) {
                color = c;
                paint.setColorFilter(new android.graphics.PorterDuffColorFilter(Ui.mix(c, 0xFFFFFFFF, 0.15f) | 0xFF000000,
                        android.graphics.PorterDuff.Mode.SRC_IN));
                invalidate();
            }
        }

        /** Its fade goes straight onto its one gradient: no offscreen pass. */
        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        void off(boolean fade) {
            on = false;
            animate().cancel();
            if (fade) {
                animate().alpha(0f).setStartDelay(0).setDuration(Ui.CLOSE).withEndAction(() -> {
                    if (!on) {
                        x.stop();
                        y.stop();
                    }
                }).start();
            } else {
                x.stop();
                y.stop();
                setAlpha(0f);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            x.stop();
            y.stop();
            animate().cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawCircle(R, R, R, paint);
        }
    }
}

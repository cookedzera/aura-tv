package app.aura.home;

import android.app.Activity;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * An open folder: its name set large and its apps as tiles on frosted glass, as on Apple TV. OK
 * opens an app, holding OK offers to take it out, Back closes.
 */
final class FolderPanel extends FrameLayout {
    interface Host {
        Tiles.Painter art(AppRepo.App a);

        boolean glass();

        Backdrop backdrop();

        void launch(AppRepo.App a, View from);

        void hold(AppRepo.App a, Card from);
    }

    private static final int COLS = 4, W = 148, H = 84, GAP = 26;

    private final Activity act;
    private final Host host;
    private final TextView title;
    private final LinearLayout col;
    private final GlassFrame box;
    private final android.widget.ScrollView scroll;
    private final LinearLayout grid;
    private final List<Card> openCards = new ArrayList<>();
    private final GlassFrame.Way way;
    private final GlassFrame.Hold hold;
    private final Runnable gone;
    private boolean shown;
    /** The first tile, which takes the focus once the folder is there. */
    private Card first;
    /** Where the folder's own tile was, on this panel (HIGH zooms out of it); negative for the middle. */
    private float fromX = -1, fromY;
    String openId;

    FolderPanel(Activity a, Host h) {
        super(a);
        act = a;
        host = h;
        setVisibility(GONE);
        setClipChildren(false);
        GlassFrame veil = new GlassFrame(a, h.backdrop(), 0, 0.55f);
        veil.edgeLight = false;
        veil.setOnClickListener(v -> {
            if (!shown) return;
            act.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            act.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            if (shown) close();
        });
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(Ui.dp(24), Ui.dp(36), Ui.dp(24), Ui.dp(36));
        title = Ui.text(a, 40, Ui.heavy, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setLetterSpacing(-0.03f);
        Ui.lift(title, 10);
        col.addView(title);
        box = new GlassFrame(a, h.backdrop(), 28, 0.46f);
        box.frost = 0.07f;
        box.edgeLight = true;
        box.setClipContent(false);
        box.setClickable(true);
        scroll = new android.widget.ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        int padH = Ui.dp(Ui.isCompact() ? 16 : 24);
        scroll.setPadding(padH, Ui.dp(20), padH, Ui.dp(22));
        grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER_HORIZONTAL);
        grid.setClipChildren(false);
        scroll.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        box.addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gl.topMargin = Ui.dp(18);
        col.addView(box, gl);
        addView(col, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        // the pivot follows the content's place, which is known only once it's laid out
        col.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> pivot());
        // HIGH: out of its tile from ×0.6 on the spring; LOW/Reduce motion: calm cross-fade
        way = new GlassFrame.Way(col, p -> {
            setAlpha(Ui.clamp(p, 0f, 1f));
            float s = Ui.calm() ? 1f : 0.6f + 0.4f * p;
            col.setScaleX(s);
            col.setScaleY(s);
            col.setTranslationY(Ui.light && !Ui.reduceMotion ? Ui.dpf(16) * (1f - p) : 0f);
        });
        hold = new GlassFrame.Hold(this, () -> {
            if (first != null) first.requestFocus();
        });
        gone = () -> {
            if (shown) return;
            setVisibility(GONE);
            clearGrid();
        };
    }

    boolean isOpen() {
        return shown;
    }

    /** Its fades go straight onto the glass and the tiles: no full-screen offscreen pass each frame. */
    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    private void clearGrid() {
        for (int r = 0; r < grid.getChildCount(); r++) {
            View rv = grid.getChildAt(r);
            if (rv instanceof ViewGroup) {
                ViewGroup row = (ViewGroup) rv;
                for (int j = 0; j < row.getChildCount(); j++) row.getChildAt(j).animate().cancel();
            }
        }
        for (Card c : openCards) c.release();
        openCards.clear();
        grid.removeAllViews();
    }

    @Override
    protected void onDetachedFromWindow() {
        way.jump(0f);
        hold.stop();
        clearGrid();
        super.onDetachedFromWindow();
    }

    void open(Folders.Folder f, List<AppRepo.App> apps) {
        // open already, made again in place (an app came or went): no second entrance
        boolean again = shown;
        if (!again) from(act.getWindow().getCurrentFocus());
        shown = true;
        openId = f.id;
        title.setText(f.name);
        clearGrid();
        scroll.scrollTo(0, 0);
        int maxContentDp = Ui.clampW(670);
        int cols = Math.max(2, Math.min(COLS, (maxContentDp + GAP) / (W + GAP)));
        int tileW = Math.min(W, Math.max(96, (maxContentDp - (cols - 1) * GAP) / cols));
        int tileH = Math.round(tileW * (H / (float) W));
        int padH = Ui.dp(Ui.isCompact() ? 16 : 24);
        scroll.setPadding(padH, Ui.dp(20), padH, Ui.dp(22));
        ViewGroup.LayoutParams blp = box.getLayoutParams();
        int gridCols = Math.max(1, Math.min(cols, apps.size()));
        int boxW = Ui.dp(Math.min(maxContentDp, gridCols * tileW + (gridCols - 1) * GAP)) + padH * 2;
        int maxBoxW = Ui.dp(Ui.clampW(670)) + padH * 2;
        if (blp != null) {
            blp.width = Math.min(boxW, Math.min(maxBoxW, Ui.dp(Ui.clampW(670 + 48))));
            box.setLayoutParams(blp);
        }
        LinearLayout row = null;
        int n = apps.size();
        Card[] cards = new Card[n];
        boolean tvos = Prefs.tvos(act) || Prefs.tileStyle(act).equals("tvos");
        boolean glass = host.glass();
        boolean rich = AllApps.rich(act);
        for (int i = 0; i < n; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(act);
                row.setClipChildren(false);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rl.topMargin = Ui.dp(18);
                grid.addView(row, rl);
            }
            final AppRepo.App a = apps.get(i);
            Cell cell = new Cell(act, host.art(a), a.color, a.label, a.pkg, tileW, tileH);
            cell.setNameMode("always", false);
            final Card card = cell.card;
            card.setId(View.generateViewId());
            if (glass && a.art == null) card.glass = host.backdrop();
            card.opaque = card.glass == null && (a.art == null || !a.art.hasAlpha());
            card.tvos = tvos;
            card.sway = rich;
            card.setGrowRoom(GAP / 2f);
            card.onClick = () -> host.launch(a, card);
            card.onLongClick = () -> host.hold(a, card);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i % cols > 0) cl.leftMargin = Ui.dp(GAP);
            row.addView(cell, cl);
            cards[i] = card;
            openCards.add(card);
        }
        for (int i = 0; i < n; i++) {
            Card c = cards[i];
            int self = c.getId();
            c.setNextFocusLeftId(i % cols == 0 ? self : cards[i - 1].getId());
            c.setNextFocusRightId(i % cols == cols - 1 || i == n - 1 ? self : cards[i + 1].getId());
            c.setNextFocusUpId(i < cols ? self : cards[i - cols].getId());
            c.setNextFocusDownId(i + cols >= n ? (i / cols < (n - 1) / cols ? cards[n - 1].getId() : self) : cards[i + cols].getId());
        }
        first = n > 0 ? cards[0] : null;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(VISIBLE);
        if (again) {
            // the panel itself may still hold the focus as it comes in: the first tile gets it then
            if (first != null && !isFocused()) first.requestFocus();
            return;
        }
        pivot();
        way.in(Ui.LOW_SHEET_IN, null);
        hold.start();
        setContentDescription(f.name);
        announceForAccessibility(f.name);
    }

    void close() {
        if (!shown) return;
        shown = false;
        openId = null;
        first = null;
        hold.stop();
        // fading out, its tiles take no focus: the arrows from the folder's own tile can't land on them
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        way.out(gone);
    }

    /** The tile it opens from: the one in focus, on the home screen (opened from a menu, it grows from the middle). */
    private void from(View focus) {
        fromX = -1;
        if (!(focus instanceof Card) || inside(focus)) return;
        int[] at = new int[2], me = new int[2];
        focus.getLocationInWindow(at);
        getLocationInWindow(me);
        // the window position already includes the tile's focus scale
        fromX = at[0] - me[0] + focus.getWidth() * focus.getScaleX() / 2f;
        fromY = at[1] - me[1] + focus.getHeight() * focus.getScaleY() / 2f;
    }

    private boolean inside(View v) {
        for (ViewParent p = v.getParent(); p != null; p = p.getParent()) if (p == this) return true;
        return false;
    }

    private void pivot() {
        col.setPivotX(fromX < 0 ? col.getWidth() / 2f : fromX - col.getLeft());
        col.setPivotY(fromX < 0 ? col.getHeight() / 2f : fromY - col.getTop());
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
}

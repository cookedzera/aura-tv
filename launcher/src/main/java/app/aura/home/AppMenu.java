package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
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

/**
 * Hold OK on an app: a small frosted menu opens beside it, the way Apple TV offers an app's
 * options. Its rows are whatever the home screen hands it; Back closes it.
 */
final class AppMenu extends FrameLayout {
    static final class Item {
        final int icon;
        final String label;
        final Runnable run;
        /** Wanted less often: it waits behind More. */
        boolean later;
        /** The tile shapes drawn in the row ({@link HomeGrid} spans), and the one it has; null without any. */
        int[] spans;
        int span;
        Pick pick;

        Item(int icon, String label, Runnable run) {
            this.icon = icon;
            this.label = label;
            this.run = run;
        }

        Item later() {
            later = true;
            return this;
        }

        /** Left and Right step through the shapes, OK takes the one picked; OK before that names them all. */
        Item shapes(int[] spans, int now, Pick pick) {
            this.spans = spans;
            span = now;
            this.pick = pick;
            return this;
        }
    }

    interface Pick {
        void span(int span);
    }

    /** Told as the menu comes and goes on LOW, where no dim layer is drawn: the rows behind it go to {@link Ui#LOW_MENU_ROWS}. */
    interface Rows {
        void dim(boolean on);
    }

    private static final int WIDTH = 260, ROW = 42;
    /** How much of Home's light is left behind the menu. */
    private static final float BEHIND = 0.42f;
    /** LOW's slide in, ms: the snappy spring's stand-in. */
    private static final int LOW_IN = 220;

    private final GlassFrame panel;
    private final TextView name, detail;
    private final android.widget.ScrollView scroll;
    private final LinearLayout list;
    private final GlassFrame.Way way;
    private final GlassFrame.Hold hold;
    private boolean shown, lowered, placed;
    /** The row the focus goes to as they're laid out. */
    private int first;
    private View recovery;
    private View firstRecovery;
    private final Runnable gone = () -> {
        if (shown) return;
        setVisibility(GONE);
        soft = null;
        anchor = null;
    };
    Rows behind;
    /** The tile the menu belongs to: the focus goes back to it as the menu closes, where it's still on show. */
    private View anchor;
    /** HIGH's dim behind the menu, 0 to 1, and LOW's slide in from the tile's side, px. */
    private float dim, slideX, slideY;
    /** What waits behind More, and the rows it came from while it's open; null otherwise. */
    private List<Item> rest, main;
    private String heading, note;
    /** Home as it was when the menu opened, out of focus; null on LOW, before Android 8, or until it's made. */
    private Bitmap soft;
    private final Paint veil = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF all = new RectF(), lit = new RectF();
    private final Path around = new Path();
    private final int[] loc = new int[2];
    private int shot;

    AppMenu(Context c, Backdrop b) {
        super(c);
        setVisibility(GONE);
        setOnClickListener(v -> {
            if (shown) hide();
        });
        setFocusable(false);
        panel = new GlassFrame(c, b, 22, SidePane.DARK);
        panel.setClipContent(false);
        panel.setClickable(true);
        panel.setFocusable(false);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(9), Ui.dp(9), Ui.dp(9), Ui.dp(9));
        col.setClipChildren(false);
        col.setClipToPadding(false);
        name = Ui.text(c, 12f, Ui.medium, 0x99FFFFFF);
        name.setPadding(Ui.dp(14), Ui.dp(5), Ui.dp(14), Ui.dp(6));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        detail = Ui.text(c, 12f, Ui.regular, 0xCCFFFFFF);
        detail.setLineSpacing(0, 1.18f);
        detail.setSingleLine(false);
        detail.setMaxLines(3);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        detail.setPadding(Ui.dp(14), Ui.dp(2), Ui.dp(14), Ui.dp(8));
        detail.setVisibility(GONE);
        col.addView(detail);
        scroll = new android.widget.ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(18));
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        int spill = Ui.dp(10);
        scroll.setPadding(spill, 0, spill, 0);
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.leftMargin = -spill;
        sl.rightMargin = -spill;
        col.addView(scroll, sl);
        panel.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(panel, new FrameLayout.LayoutParams(Ui.dp(WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT));
        // HIGH pops out of the tile from ×0.85 about the edge facing it and dims the rest; LOW slides 16 dp
        way = new GlassFrame.Way(panel, p -> {
            float a = Ui.clamp(p, 0f, 1f);
            panel.setAlpha(a);
            float s = Ui.calm() ? 1f : 0.85f + 0.15f * p;
            panel.setScaleX(s);
            panel.setScaleY(s);
            boolean slide = Ui.light && !Ui.reduceMotion;
            panel.setTranslationX(slide ? slideX * (1f - p) : 0f);
            panel.setTranslationY(slide ? slideY * (1f - p) : 0f);
            dim = Ui.light ? 0f : a;
            if (!Ui.light) invalidate();
        });
        hold = new GlassFrame.Hold(this, () -> {
            if (firstRecovery != null) firstRecovery.requestFocus();
            else if (list.getChildCount() > 0) list.getChildAt(Math.min(first, list.getChildCount() - 1)).requestFocus();
        });
    }

    @Override
    public boolean hasOverlappingRendering() {
        return !Ui.light && super.hasOverlappingRendering();
    }

    boolean isOpen() {
        return shown;
    }

    /** Opens beside {@code anchor} (to its right if there's room, else its left), first row focused. */
    void show(View anchor, String label, List<Item> items) {
        show(anchor, label, null, items);
    }

    /** As {@link #show(View, String, List)}, with an optional short note (such as an episode synopsis) above the choices. */
    void show(View anchor, String label, String note, List<Item> items) {
        // how the screen looked before the menu: not from one menu to the next
        if (!shown) photograph();
        shown = true;
        if (this.anchor != anchor) light(false);
        this.anchor = anchor;
        light(true);
        heading = label;
        this.note = note;
        main = null;
        rest = new ArrayList<>();
        List<Item> first = new ArrayList<>();
        for (Item it : items) (it.later ? rest : first).add(it);
        // one row alone isn't worth a page of its own
        if (rest.size() > 1) {
            Item more = new Item(R.drawable.ic_more, getContext().getString(R.string.menu_more), this::showRest);
            first.add(more);
            items = first;
        }
        placed = false;
        lay(items, 0);
        way.jump(0f);
        way.in(LOW_IN, null);
        if (Ui.light && behind != null && !lowered) {
            lowered = true;
            behind.dim(true);
        }
        announceForAccessibility(label);
    }

    private void showRest() {
        main = new ArrayList<>(shownItems);
        lay(rest, 0);
    }

    /** Back inside More goes to the rows it came from; false when the menu itself should close. */
    boolean back() {
        if (!shown || main == null) return false;
        List<Item> to = main;
        main = null;
        lay(to, to.size() - 1);
        return true;
    }

    /** Left or Right, which only a row with shapes in it uses. */
    void sideways(int by) {
        View v = list.findFocus();
        if (v instanceof Pad && ((Pad) v).getTag() instanceof Shapes) ((Shapes) v.getTag()).step(by);
    }

    /** The tile a menu is for stays lit and lifted while the menu has the focus. */
    private void light(boolean on) {
        if (anchor instanceof Lit) ((Lit) anchor).keepLit(on);
    }

    private void photograph() {
        final int mine = ++shot;
        soft = null;
        if (Ui.light || android.os.Build.VERSION.SDK_INT < 26 || !(getContext() instanceof android.app.Activity) || getWidth() <= 0) return;
        final Bitmap to = Bitmap.createBitmap(256, 144, Bitmap.Config.ARGB_8888);
        try {
            android.view.PixelCopy.request(((android.app.Activity) getContext()).getWindow(), to, result -> {
                if (result != android.view.PixelCopy.SUCCESS || mine != shot || !shown) return;
                soft = Backdrop.blur(to, 2);
                invalidate();
            }, getHandler() != null ? getHandler() : new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (RuntimeException e) {
            // no window to copy from yet: the plain dim stands in
        }
    }

    private List<Item> shownItems = new ArrayList<>();

    /** Puts these rows in the panel, beside the tile, with the focus on the one at {@code at}. */
    private void lay(List<Item> items, int at) {
        shownItems = items;
        first = at;
        // beside the app itself, with its name under it, the menu needs no title of its own
        boolean named = anchor != null && heading.contentEquals(anchor.getContentDescription() == null ? "" : anchor.getContentDescription());
        name.setText(heading);
        name.setVisibility(named || heading.isEmpty() ? GONE : VISIBLE);
        if (note != null && !note.trim().isEmpty()) {
            detail.setText(note.trim());
            detail.setVisibility(VISIBLE);
        } else {
            detail.setText("");
            detail.setVisibility(GONE);
        }
        list.removeAllViews();
        int n = items.size();
        View[] rows = new View[n];
        for (int i = 0; i < n; i++) {
            View r = row(items.get(i));
            r.setId(View.generateViewId());
            rows[i] = r;
            list.addView(r, rowParams());
        }
        for (int i = 0; i < n; i++) {
            View r = rows[i];
            int self = r.getId();
            r.setNextFocusLeftId(self);
            r.setNextFocusRightId(self);
            r.setNextFocusUpId(rows[(i - 1 + n) % n].getId());
            r.setNextFocusDownId(rows[(i + 1) % n].getId());
        }
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(VISIBLE);
        View screen = (View) getParent();
        int sw = screen.getWidth(), sh = screen.getHeight();
        float edge = Ui.dpf(24);
        int maxH = sh > 0 ? Math.max(Ui.dp(180), Math.round(sh - edge * 2)) : Integer.MAX_VALUE;
        int w = Ui.dp(WIDTH);
        LinearLayout.LayoutParams sl = (LinearLayout.LayoutParams) scroll.getLayoutParams();
        sl.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        scroll.setLayoutParams(sl);
        panel.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int h = panel.getMeasuredHeight();
        if (h > maxH) {
            int chrome = h - scroll.getMeasuredHeight();
            sl.height = Math.max(Ui.dp(120), maxH - chrome);
            scroll.setLayoutParams(sl);
            panel.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            h = panel.getMeasuredHeight();
        }
        int[] spot = new int[2], me = new int[2];
        anchor.getLocationInWindow(spot);
        screen.getLocationInWindow(me);
        // the tile's visible box as grown by focus (the window position already includes the scale)
        float aw = anchor.getWidth() * anchor.getScaleX(), ah = anchor.getHeight() * anchor.getScaleY();
        float ax = spot[0] - me[0], ay = spot[1] - me[1];
        float gap = Ui.dpf(18);
        float x = ax + aw + gap, y;
        boolean right = x + w <= sw - edge, beside = right || ax - w - gap >= edge, below = false;
        if (beside) {
            if (!right) x = ax - w - gap;
            y = Math.max(edge, Math.min(ay + ah / 2f - h / 2f, sh - h - edge));
        } else {
            // no room on either side (a lone widget stretched across the row): just below it, else above
            x = Math.max(edge, Math.min(ax + Ui.dpf(24), sw - w - edge));
            below = ay + ah + gap + h <= sh - edge;
            y = below ? ay + ah + gap : Math.max(edge, ay - h - gap);
        }
        // More and back: the same edge, whatever the tile was doing when each was measured
        if (placed) x = ((FrameLayout.LayoutParams) panel.getLayoutParams()).leftMargin;
        placed = true;
        // placed by margins, so the entrance below can use the translation and scale freely
        FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) panel.getLayoutParams();
        l.leftMargin = Math.round(x);
        l.topMargin = Math.round(y);
        panel.setLayoutParams(l);
        // it comes from the tile's side, or from under or over it: HIGH grows from the edge facing
        // the tile, level with its middle; LOW slides from that side
        panel.setPivotX(beside ? (right ? 0f : w) : Ui.clamp(ax + aw / 2f - x, 0f, w));
        panel.setPivotY(beside ? Ui.clamp(ay + ah / 2f - y, 0f, h) : (below ? 0f : h));
        slideX = beside ? Ui.dpf(right ? -16 : 16) : 0f;
        slideY = beside ? 0f : Ui.dpf(below ? -16 : 16);
        hold.start();
    }

    /** A failed shortcut is a decision for the room, not a contextual tile menu. */
    void recover(View source, String destination, String explanation, List<Item> items) {
        Context c = getContext();
        anchor = source;
        shown = true;
        removeCallbacks(gone);
        panel.setVisibility(GONE);
        LinearLayout card = new LinearLayout(c);
        card.setPadding(Ui.dp(34), Ui.dp(34), Ui.dp(30), Ui.dp(34));
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(Ui.dp(268));
        card.setClickable(true);
        android.graphics.drawable.GradientDrawable surface = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xff253d46,0xff1a2734,0xff131b27});
        surface.setCornerRadius(Ui.dpf(30));
        surface.setStroke(Ui.hair(), 0x4cffffff);
        card.setBackground(surface);
        LinearLayout message = new LinearLayout(c);
        message.setOrientation(LinearLayout.VERTICAL);
        LinearLayout brand = new LinearLayout(c);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.addView(new Horizon.Mark(c),Ui.dp(26),Ui.dp(26));
        TextView home = Ui.text(c,16,Ui.semibold,0xffa4ead9);
        home.setText(R.string.home_ok);
        home.setPadding(Ui.dp(9),0,0,0);
        brand.addView(home);
        message.addView(brand);
        TextView title = Ui.text(c,32,Ui.bold,0xfff6faff);
        title.setPadding(0,Ui.dp(17),0,Ui.dp(10));
        title.setSingleLine(false);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setText(destination);
        message.addView(title);
        TextView body = Ui.text(c,17,Ui.regular,0xffd3dfe7);
        body.setSingleLine(false);
        body.setLineSpacing(Ui.dpf(3),1f);
        body.setText(explanation);
        message.addView(body);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f);
        left.rightMargin=Ui.dp(34);
        card.addView(message,left);
        LinearLayout buttons = new LinearLayout(c);
        buttons.setOrientation(LinearLayout.VERTICAL);
        buttons.setClipChildren(false);
        card.addView(buttons,new LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f));
        for (Item option : items) {
            View button = row(option,true);
            button.setId(View.generateViewId());
            button.setNextFocusLeftId(button.getId());
            button.setNextFocusRightId(button.getId());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,Ui.dp(54));
            if(buttons.getChildCount()>0)lp.topMargin=Ui.dp(9);
            buttons.addView(button,lp);
        }
        firstRecovery=buttons.getChildAt(0);
        recovery=card;
        addView(card,new LayoutParams(Math.min(Ui.dp(730), Math.max(Ui.dp(512), getResources().getDisplayMetrics().widthPixels-Ui.dp(64))),
                LayoutParams.WRAP_CONTENT,Gravity.CENTER));
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(VISIBLE);
        hold.start();
        announceForAccessibility(destination + ". " + explanation);
    }

    void hide() {
        if (!shown) return;
        shown = false;
        hold.stop();
        // the focus back on its tile where that's on show (an open folder's), never left on a row fading out
        if (hasFocus() && anchor != null && anchor.isShown()) anchor.requestFocus();
        light(false);
        main = null;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        if (lowered) {
            lowered = false;
            if (behind != null) behind.dim(false);
        }
        if (recovery != null) {
            setVisibility(GONE);
            removeView(recovery);
            recovery = firstRecovery = null;
            panel.setVisibility(VISIBLE);
            dim = 0f;
            anchor = null;
        } else way.out(gone);
    }

    /** HIGH puts the rest of the screen out of focus and in the dark, all but the tile; LOW draws no full-screen layer. */
    @Override
    protected void dispatchDraw(Canvas c) {
        if (recovery != null) c.drawColor(0xb4060b14);
        else if (dim > 0f) drawBehind(c);
        super.dispatchDraw(c);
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

    private void drawBehind(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (soft != null && veil.getShader() == null) {
            BitmapShader s = new BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setScale(w / (float) soft.getWidth(), h / (float) soft.getHeight());
            s.setLocalMatrix(m);
            veil.setShader(s);
            int k = Math.round(255 * BEHIND);
            veil.setColorFilter(new android.graphics.LightingColorFilter(0xFF000000 | k << 16 | k << 8 | k, 0));
        } else if (soft == null && veil.getShader() != null) {
            veil.setShader(null);
            veil.setColorFilter(null);
        }
        veil.setColor(0xFF000000);
        veil.setAlpha(Math.round(255 * dim * (soft != null ? 1f : 1f - BEHIND)));
        all.set(0, 0, w, h);
        if (!(anchor instanceof Lit) || !anchor.isShown()) {
            c.drawRect(all, veil);
            return;
        }
        View card = anchor;
        Lit tile = (Lit) anchor;
        getLocationInWindow(loc);
        float x = loc[0], y = loc[1], k = card.getScaleX(), out = tile.litEdge() * k;
        card.getLocationInWindow(loc);
        lit.set(loc[0] - x - out, loc[1] - y - out, loc[0] - x + card.getWidth() * k + out, loc[1] - y + card.getHeight() * k + out);
        float r = tile.corner() * k + out;
        if (android.os.Build.VERSION.SDK_INT >= 29) c.drawDoubleRoundRect(all, 0, 0, lit, r, r, veil);
        else {
            around.rewind();
            around.setFillType(Path.FillType.EVEN_ODD);
            around.addRect(all, Path.Direction.CW);
            around.addRoundRect(lit, r, r, Path.Direction.CW);
            c.drawPath(around, veil);
        }
    }

    /** The shapes a tile can take, small to large, the picked one bright. */
    private static final class Shapes extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Item item;
        int at;
        private int tint = 0xFFFFFFFF;

        Shapes(Context c, Item it) {
            super(c);
            item = it;
            for (int i = 0; i < it.spans.length; i++) if (it.spans[i] == it.span) at = i;
        }

        int picked() {
            return item.spans[at];
        }

        void step(int by) {
            int to = Math.max(0, Math.min(item.spans.length - 1, at + by));
            if (to == at) return;
            at = to;
            invalidate();
            announceForAccessibility(getContext().getString(nameOf(picked())));
        }

        static int nameOf(int span) {
            return span == HomeGrid.SMALL ? R.string.tile_small : span == HomeGrid.WIDE ? R.string.tile_wide : R.string.tile_large;
        }

        void tint(int c) {
            tint = c;
            invalidate();
        }

        private static float wide(int span) {
            return Ui.dpf(span == HomeGrid.SMALL ? 17 : 31);
        }

        @Override
        protected void onMeasure(int w, int h) {
            float sum = Ui.dpf(5) * (item.spans.length - 1);
            for (int s : item.spans) sum += wide(s);
            setMeasuredDimension(Math.round(sum), Ui.dp(24));
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = 0, mid = getHeight() / 2f;
            for (int i = 0; i < item.spans.length; i++) {
                int s = item.spans[i];
                float w = wide(s), h = Ui.dpf(s == HomeGrid.LARGE ? 23 : 12), r = Ui.dpf(s == HomeGrid.LARGE ? 5 : 3.5f);
                p.setColor(Ui.withAlpha(tint, i == at ? 255 : 77));
                c.drawRoundRect(x, mid - h / 2f, x + w, mid + h / 2f, r, r, p);
                x += w + Ui.dpf(5);
            }
        }
    }

    private View row(Item it) {
        return row(it, false);
    }

    private View row(Item it, boolean large) {
        Pad p = new Pad(getContext(), null, large ? 13 : 15, 0f);
        if (!large) p.focusScale = 1.01f;
        p.plainColor = large ? 0x17ffffff : 0x00FFFFFF;
        if (large) p.quickFocus();
        p.edgeLight = false;
        p.row = large;
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(it.icon);
        int size = Ui.dp(large ? 23 : 18);
        r.addView(icon, new LinearLayout.LayoutParams(size, size));
        TextView t = Ui.text(getContext(), large ? 17f : 13.5f, Ui.semibold, 0xFFFFFFFF);
        t.setText(it.label);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(t, 11f);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(12);
        r.addView(t, tl);
        p.tint(icon, 0.85f);
        p.tint(t, 1f);
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = it.run;
        if (it.icon == R.drawable.ic_more) {
            r.addView(p.tint(ControlCenter.icon(getContext(), R.drawable.ic_chevron), .6f), new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14)));
        }
        if (it.spans != null) {
            Shapes s = new Shapes(getContext(), it);
            r.addView(s);
            p.setTag(s);
            p.fillListener = f -> s.tint(Ui.mix(0xFFFFFFFF, 0xFF15171B, f));
            p.onClick = () -> {
                if (s.picked() == it.span) it.run.run();
                else it.pick.span(s.picked());
            };
        }
        return p;
    }

    private static LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ROW));
        return l;
    }
}

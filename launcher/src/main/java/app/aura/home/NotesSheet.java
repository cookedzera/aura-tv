package app.aura.home;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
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
 * Every notification, in Control Center's own pane: OK opens one, holding OK dismisses it, and the
 * last row clears them all. Control Center reads them and hands them over; this only shows them.
 */
final class NotesSheet extends GlassFrame {
    interface Host {
        void open(MediaWatch.Note note, View from);

        void dismiss(MediaWatch.Note note);

        void clear(List<MediaWatch.Note> notes);

        /** The app's name and icon, {@code {String, Drawable}}. */
        Object[] face(String pkg);

        void back();
    }

    /** As many as anyone reads on a TV; the newest first. */
    static final int MOST = 20;
    /** dp: a notification's card. */
    static final int CARD_H = 58;

    private final Context act;
    private final Host host;
    private LinearLayout list;
    private SidePane.Scroller scroll;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes the focus. */
    private boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };

    NotesSheet(Context c, Backdrop b, Host h) {
        super(c, b, SidePane.RADIUS, SidePane.DARK);
        act = c;
        host = h;
        setClipContent(false);
        setVisibility(View.GONE);
        setContentDescription(c.getString(R.string.notifications_title));
        hold = new GlassFrame.Hold(this, this::focusFirst);
        way = new GlassFrame.Way(this, SidePane.slideAt(this));
    }

    private void ensureContent() {
        if (list != null) return;
        Context c = act;
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, Ui.dp(14), 0, Ui.dp(8));
        col.setClickable(true);
        col.setFocusable(false);
        TextView status = SidePane.status(c);
        status.setText(c.getString(R.string.notes_hold_ok));
        LinearLayout head = SidePane.head(c, c.getString(R.string.notifications_title), status, null, 0, 0, host::back);
        head.setPadding(Ui.dp(SidePane.PAD), 0, Ui.dp(SidePane.PAD), 0);
        col.addView(head);
        scroll = new SidePane.Scroller(c);
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(Ui.dp(SidePane.PAD), Ui.dp(6), Ui.dp(SidePane.PAD), Ui.dp(10));
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(4);
        col.addView(scroll, sl);
        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    private void focusFirst() {
        if (list != null && list.getChildCount() > 0) list.getChildAt(0).requestFocus();
    }

    void open(List<MediaWatch.Note> notes) {
        ensureContent();
        closing = false;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        scroll.scrollTo(0, 0);
        show(notes);
        setVisibility(View.VISIBLE);
        way.in(Ui.LOW_SHEET_IN, null);
        hold.start();
        announceForAccessibility(getContentDescription());
    }

    void close() {
        if (getVisibility() != View.VISIBLE) return;
        hold.stop();
        closing = true;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        way.out(gone);
    }

    /** The list as it is now; the focus stays on the same notification, or on what took its place. */
    void show(List<MediaWatch.Note> notes) {
        ensureContent();
        View focused = list.findFocus();
        int at = focused != null ? list.indexOfChild(focused) : -1;
        Object keep = focused != null ? focused.getTag() : null;
        list.removeAllViews();
        int n = Math.min(MOST, notes.size());
        long now = System.currentTimeMillis();
        boolean clearable = false;
        for (int i = 0; i < n; i++) {
            MediaWatch.Note note = notes.get(i);
            clearable |= note.clearable;
            Pad card = card(act);
            bind(card, note, host.face(note.pkg), now, 0);
            card.setTag(note.key);
            card.onClick = () -> host.open(note, card);
            card.onLongClick = () -> host.dismiss(note);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(CARD_H));
            if (i > 0) p.topMargin = Ui.dp(8);
            list.addView(card, p);
        }
        if (clearable) {
            final List<MediaWatch.Note> all = new ArrayList<>(notes);
            SidePane.Row clear = new SidePane.Row(act, act.getString(R.string.clear_all), false);
            clear.plainColor = SidePane.LIST;
            clear.setTag("clear");
            clear.onClick = () -> host.clear(all);
            LinearLayout.LayoutParams p = SidePane.Row.size();
            p.topMargin = Ui.dp(12);
            list.addView(clear, p);
        }
        int rows = list.getChildCount();
        for (int i = 0; i < rows; i++) list.getChildAt(i).setId(View.generateViewId());
        for (int i = 0; i < rows; i++) {
            View v = list.getChildAt(i);
            v.setNextFocusLeftId(v.getId());
            v.setNextFocusRightId(v.getId());
            v.setNextFocusUpId(list.getChildAt(Math.max(0, i - 1)).getId());
            v.setNextFocusDownId(list.getChildAt(Math.min(rows - 1, i + 1)).getId());
        }
        if (at < 0 || rows == 0 || !isOpen()) return;
        for (int i = 0; i < rows; i++) {
            if (keep != null && keep.equals(list.getChildAt(i).getTag()) && list.getChildAt(i).requestFocus()) return;
        }
        list.getChildAt(Math.min(at, rows - 1)).requestFocus();
    }

    /** A notification: the app's round icon, its name and how long ago, then what it says. */
    static Pad card(Context a) {
        Pad row = new Pad(a, null, 20, 0f);
        row.plainColor = SidePane.TILE;
        row.edgeLight = false;
        row.focusScale = 1.03f;
        LinearLayout rr = new LinearLayout(a);
        rr.setGravity(Gravity.CENTER_VERTICAL);
        rr.setPadding(Ui.dp(12), 0, Ui.dp(14), 0);
        ImageView ic = new ImageView(a);
        ic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ic.setClipToOutline(true);
        ic.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        rr.addView(ic, new LinearLayout.LayoutParams(Ui.dp(32), Ui.dp(32)));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(line(row, 9.5f, Ui.medium, .62f));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = Ui.dp(1);
        col.addView(line(row, 12.5f, Ui.semibold, 1f), tl);
        col.addView(line(row, 10.5f, Ui.regular, .75f));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cl.leftMargin = Ui.dp(11);
        rr.addView(col, cl);
        row.addView(rr, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return row;
    }

    private static TextView line(Pad row, float sp, android.graphics.Typeface face, float alpha) {
        TextView t = row.tint(Ui.text(row.getContext(), sp, face, 0xFFFFFFFF), alpha);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** {@code more}: how many others wait behind it, counted on the quiet line. */
    static void bind(Pad card, MediaWatch.Note n, Object[] face, long now, int more) {
        LinearLayout row = (LinearLayout) card.getChildAt(0), col = (LinearLayout) row.getChildAt(1);
        ImageView icon = (ImageView) row.getChildAt(0);
        if (icon.getDrawable() != face[1]) icon.setImageDrawable((Drawable) face[1]);
        // an app that gave no time (or a clock not yet set after a restart) shows just its name
        boolean dated = n.when > 0 && now - n.when >= 0 && now - n.when < 30L * 86_400_000L;
        ((TextView) col.getChildAt(0)).setText(face[0] + (dated ? "  ·  " + Habits.ago(now - n.when) : "") + (more > 0 ? "  ·  +" + more : ""));
        ((TextView) col.getChildAt(1)).setText(n.title);
        TextView body = (TextView) col.getChildAt(2);
        body.setText(n.text);
        body.setVisibility(n.text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onDetachedFromWindow() {
        hold.stop();
        way.jump(0f);
        super.onDetachedFromWindow();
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

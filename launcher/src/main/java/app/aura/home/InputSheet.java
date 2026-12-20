package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Control Center's inputs as a deck of device cards, two to a row: each source with the glyph of
 * what's plugged in (a console, a box, a computer, a soundbar, the TV's own tuner), the device's own
 * name over HDMI-CEC, its port and whether it's live. Cards keep the ports' order, so a device is
 * always where you remember it; the one that's live has the focus as the deck opens. It takes the
 * board's place, as the Wi-Fi and Bluetooth sheets do; Back returns to the board.
 */
final class InputSheet extends GlassFrame {
    interface Host {
        void open(Intent intent, View from);

        default void back() { }
    }

    /** What's on a port, for its glyph: told from the device's own name, else from what CEC says it is. */
    static final int HDMI = 0, CONSOLE = 1, BOX = 2, COMPUTER = 3, AUDIO = 4, TUNER = 5, AV = 6;

    private static final Pattern CONSOLES = Pattern.compile("playstation|\\bps ?[345]\\b|xbox|nintendo|switch|steam ?deck|rog ally|\\bwii\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMPUTERS = Pattern.compile("macbook|\\bmac\\b|imac|laptop|\\bpc\\b|windows|thinkpad|desktop|\\bnuc\\b|chromebook", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPEAKERS = Pattern.compile("sound ?bar|sonos|bose|denon|yamaha|marantz|onkyo|\\be?arc\\b|receiver|home ?theat|\\bhw-|\\bjbl\\b|\\bavr\\b|amplif|heos", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOXES = Pattern.compile("apple ?tv|fire ?tv|fire ?stick|chromecast|google ?tv|roku|shield|mi ?box|\\bstick\\b|tata ?(play|sky)|airtel|\\bdish\\b|d2h|sun direct|videocon|set.?top|\\bstb\\b|decoder|sky ?q|humax|tivo|blu-?ray|\\bbd\\b|\\bdvd\\b|\\bdth\\b|hathway|jio ?fiber|android box", Pattern.CASE_INSENSITIVE);

    /** One source as Control Center read it. */
    static final class Source {
        final String id;
        /** The device's own name where CEC gives one, else the port's ("HDMI 2", "Antenna"). */
        final String name;
        /** The port as the TV names it ("HDMI 2"); empty when the name is already the port. */
        final String port;
        final String state;
        final int kind;
        final boolean live, standby;
        final Intent intent;

        Source(String id, String name, String port, String state, int kind, boolean live, boolean standby, Intent intent) {
            this.id = id;
            this.name = name;
            this.port = name.equals(port) ? "" : port;
            this.state = state;
            this.kind = kind;
            this.live = live;
            this.standby = standby;
            this.intent = intent;
        }

        int glyph() {
            return glyphOf(kind);
        }
    }

    /**
     * The kind of device behind {@code name}: its own name first (a "PlayStation 5" is a console
     * whatever CEC calls it), then what CEC says it is ({@link Cec#type}), then the port itself.
     */
    static int kindOf(String name, int cecType, boolean hdmi, boolean tuner) {
        if (tuner) return TUNER;
        if (name != null) {
            if (CONSOLES.matcher(name).find()) return CONSOLE;
            if (COMPUTERS.matcher(name).find()) return COMPUTER;
            if (SPEAKERS.matcher(name).find()) return AUDIO;
            if (BOXES.matcher(name).find()) return BOX;
        }
        if (cecType == Cec.AUDIO) return AUDIO;
        if (cecType == Cec.PLAYBACK || cecType == Cec.TUNER || cecType == Cec.RECORDER) return BOX;
        return hdmi ? HDMI : AV;
    }

    static int glyphOf(int kind) {
        switch (kind) {
            case CONSOLE: return R.drawable.ic_console;
            case BOX: return R.drawable.ic_box;
            case COMPUTER: return R.drawable.ic_laptop;
            case AUDIO: return R.drawable.ic_soundbar;
            case TUNER: return R.drawable.ic_antenna;
            case AV: return R.drawable.ic_av;
            default: return R.drawable.ic_hdmi;
        }
    }

    static final int GREEN = 0xFF30D158, AMBER = 0xFFFF9F0A;
    /** A source with nothing plugged in sits back, this much of its light. */
    private static final float QUIET = 0.62f;
    private final Context act;
    private final Host host;
    private ScrollView scroll;
    private LinearLayout list;
    private TextView status;
    private final List<Pad> cards = new ArrayList<>();
    private Pad lead;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes the focus. */
    private boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };

    InputSheet(Context a, Backdrop b, Host h) {
        super(a, b, SidePane.RADIUS, SidePane.DARK);
        act = a;
        host = h;
        setClipContent(false);
        setVisibility(View.GONE);
        setContentDescription(a.getString(R.string.inputs_title));
        hold = new GlassFrame.Hold(this, this::focusLead);
        way = new GlassFrame.Way(this, SidePane.slideAt(this));
    }

    private void ensureContent() {
        if (list != null) return;
        Context a = act;
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(SidePane.PAD), Ui.dp(14), Ui.dp(SidePane.PAD), Ui.dp(12));
        // clip scroll at its own bounds so overflow cards never spill past the panel's bottom,
        // while leaving padding unclipped so scroll's side room extends into col's horizontal inset
        col.setClipChildren(true);
        col.setClipToPadding(false);
        col.setClickable(true);
        col.setFocusable(false);
        status = SidePane.status(a);
        SidePane.addHead(col, SidePane.head(a, a.getString(R.string.inputs_title), status, null, 0, 0, host::back));
        scroll = new SidePane.Scroller(a);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        // room on every side for a focused card (1.08x) to grow inside scroll's clipped bounds; above and
        // below it's the list's own, since scrolling to the last card leaves a scroller's padding out
        scroll.setPadding(Ui.dp(10), 0, Ui.dp(10), 0);
        list = new SidePane.Group(a);
        list.setClipToPadding(false);
        list.setPadding(0, Ui.dp(6), 0, Ui.dp(6));
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(4);
        sl.leftMargin = sl.rightMargin = -Ui.dp(10);
        col.addView(scroll, sl);
        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    /** The live source's card, else the first: where the focus lands as the deck opens. */
    private void focusLead() {
        View to = lead != null ? lead : cards.isEmpty() ? null : cards.get(0);
        if (to != null) to.requestFocus();
    }

    void open(List<Source> sources) {
        ensureContent();
        for (Pad c : cards) c.animate().cancel();
        list.removeAllViews();
        cards.clear();
        lead = null;
        scroll.scrollTo(0, 0);
        int live = 0;
        for (Source s : sources) if (s.live) live++;
        status.setText(act.getResources().getQuantityString(R.plurals.n_sources, sources.size(), sources.size())
                + (live > 0 ? "  ·  " + act.getString(R.string.n_live, live) : ""));
        for (Source s : sources) {
            Pad card = card(s);
            list.addView(card, SidePane.Row.size(true, false));
            cards.add(card);
            if (lead == null && s.live) lead = card;
        }
        int n = cards.size();
        for (int i = 0; i < n; i++) cards.get(i).setId(View.generateViewId());
        for (int i = 0; i < n; i++) {
            Pad c = cards.get(i);
            c.setNextFocusLeftId(c.getId());
            c.setNextFocusRightId(c.getId());
            c.setNextFocusUpId(cards.get(Math.max(0, i - 1)).getId());
            c.setNextFocusDownId(cards.get(Math.min(n - 1, i + 1)).getId());
        }
        closing = false;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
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
        for (Pad c : cards) c.animate().cancel();
        way.out(gone);
    }

    @Override
    protected void onDetachedFromWindow() {
        hold.stop();
        way.jump(0f);
        for (Pad c : cards) c.animate().cancel();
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

    /**
     * A device's row: its glyph, its name over the port it's on, and how it's doing in words beside a
     * dot. One with nothing plugged in sits back until it has the focus.
     */
    private Pad card(Source s) {
        ImageView glyph = new ImageView(act);
        glyph.setImageResource(s.glyph());
        glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
        SidePane.Row p = new SidePane.Row(act, glyph, s.name, s.port.isEmpty() ? null : s.port, s.state, false);
        LinearLayout col = (LinearLayout) p.getChildAt(0);
        View dot = new View(act);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(s.live ? GREEN : s.standby ? AMBER : 0x59FFFFFF);
        dot.setBackground(g);
        dot.setVisibility(s.kind == TUNER ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(6), Ui.dp(6));
        dl.leftMargin = Ui.dp(8);
        col.addView(dot, dl);
        if (!s.live && !s.standby && s.kind != TUNER) {
            // its words and glyph sit back
            col.setAlpha(QUIET);
            p.fillListener = f -> {
                col.setAlpha(QUIET + (1f - QUIET) * f);
                g.setColor(Ui.mix(0x59FFFFFF, 0x4015171B, f));
            };
        }
        p.setContentDescription(s.name + (s.port.isEmpty() ? "" : ", " + s.port) + ", " + s.state);
        p.onClick = () -> host.open(s.intent, p);
        return p;
    }
}

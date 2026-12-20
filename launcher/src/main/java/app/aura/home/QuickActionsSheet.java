package app.aura.home;

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Control Center's Quick Actions sheet: toggles Game Mode (cutting background effects for lowest
 * latency), triggers configured Wake-on-LAN / local webhook / pinned-input shortcuts, and opens the
 * phone companion organizer. Built with a {@link Context} so it runs identically in both
 * {@link HomeActivity} and {@link LivePanel}.
 */
final class QuickActionsSheet extends GlassFrame {
    interface Host {
        void close();

        void hud(int icon, String text);

        void openInput(String inputId);

        void gameModeChanged(boolean on);

        void openCompanion();

        default void nightGlassChanged() { }
    }

    private static final int GREEN = 0xFF30D158, AMBER = 0xFFFF9F0A;
    private static final String TAG_GAME = "game_mode";
    private static final String TAG_NIGHT = "night_glass";
    private static final String TAG_COMPANION = "companion_web";

    private final Context act;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private LinearLayout list;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    private SidePane.Row nightRow;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes focus. */
    private boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };

    QuickActionsSheet(Context a, Backdrop b, Host h) {
        super(a, b, SidePane.RADIUS, SidePane.DARK);
        act = a;
        host = h;
        setClipContent(false);
        setVisibility(View.GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setContentDescription(a.getString(R.string.quick_actions));
        hold = new GlassFrame.Hold(this, this::focusFirst);
        way = new GlassFrame.Way(this, SidePane.slideAt(this));
    }

    private void ensureContent() {
        if (list != null) return;
        Context a = act;
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(12));
        col.setClipToPadding(false);
        col.setClickable(true);
        col.setFocusable(false);

        status = SidePane.status(a);
        SidePane.addHead(col, SidePane.head(a, a.getString(R.string.quick_actions), status, null, 0, 0, host::close));

        ScrollView scroll = new SidePane.Scroller(a);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));

        list = new SidePane.Group(a);
        list.setClipToPadding(false);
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

    void open() {
        ensureContent();
        closing = false;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(View.VISIBLE);
        rebuild();
        way.in(Ui.calm() ? Ui.LOW_FOCUS_IN : Ui.LOW_SHEET_IN, null);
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

    /** Back dismisses the sheet via its host; returns true if the sheet was open. */
    boolean back() {
        if (!isOpen()) return false;
        host.close();
        return true;
    }

    void rebuild() {
        ensureContent();
        boolean gameOn = QuickActions.gameModeOn(act);
        List<QuickActions.Action> actions = QuickActions.all(act);
        if (actions == null) actions = new ArrayList<>();

        updateStatus(gameOn);

        View focused = list.findFocus();
        Object keep = focused != null && focused.getParent() == list ? focused.getTag() : null;
        list.removeAllViews();

        List<Pad> rows = new ArrayList<>();

        Pad gameRow = gameModeRow(gameOn);
        list.addView(gameRow, SidePane.Row.size(true, false));
        rows.add(gameRow);

        Pad ngRow = nightGlassRow();
        list.addView(ngRow, SidePane.Row.size(true, false));
        rows.add(ngRow);

        int customCount = 0;
        for (QuickActions.Action a : actions) {
            if (a == null || QuickActions.KIND_GAME.equals(a.kind)) continue;
            Pad r = actionRow(a);
            list.addView(r, SidePane.Row.size(true, customCount == 0));
            rows.add(r);
            customCount++;
        }

        if (customCount == 0) {
            TextView empty = Ui.text(act, 12, Ui.regular, 0xc5edf3ff);
            empty.setSingleLine(false);
            empty.setMaxLines(3);
            empty.setLineSpacing(Ui.dpf(2), 1f);
            empty.setText(act.getString(R.string.quick_actions_empty));
            empty.setPadding(Ui.dp(6), Ui.dp(18), Ui.dp(6), Ui.dp(6));
            list.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        Pad companionRow = companionRow();
        list.addView(companionRow, SidePane.Row.size(false, true));
        rows.add(companionRow);

        for (int i = 0; i < rows.size(); i++) {
            Pad r = rows.get(i);
            r.setId(View.generateViewId());
        }
        for (int i = 0; i < rows.size(); i++) {
            Pad r = rows.get(i);
            int self = r.getId();
            r.setNextFocusLeftId(self);
            r.setNextFocusRightId(self);
            r.setNextFocusUpId(i == 0 ? self : rows.get(i - 1).getId());
            r.setNextFocusDownId(i == rows.size() - 1 ? self : rows.get(i + 1).getId());
        }

        boolean kept = false;
        if (keep != null) {
            for (Pad r : rows) {
                if (keep.equals(r.getTag())) {
                    kept = r.requestFocus();
                    break;
                }
            }
        }
        if (!kept && isOpen() && keep != null) focusFirst();
    }

    private void updateStatus(boolean gameOn) {
        if (status == null) return;
        boolean nightOn = NightGlass.active(act);
        if (gameOn && nightOn) {
            status.setText(act.getString(R.string.game_mode_on) + "  ·  " + act.getString(R.string.night_glass));
        } else if (gameOn) {
            status.setText(act.getString(R.string.game_mode_on));
        } else if (nightOn) {
            status.setText(act.getString(R.string.night_glass) + "  ·  "
                    + act.getString(R.string.night_glass_value, NightGlass.dim(act), NightGlass.kelvin(act)));
        } else {
            status.setText(act.getString(R.string.actions_idle));
        }
    }

    private Pad nightGlassRow() {
        SidePane.Row p = new SidePane.Row(act, ControlCenter.icon(act, R.drawable.ic_moon), act.getString(R.string.night_glass),
                act.getString(R.string.night_glass_short), "", false) {
            @Override
            public boolean onKeyDown(int code, KeyEvent e) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    stepNightDim(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 10 : -10);
                    return true;
                }
                return super.onKeyDown(code, e);
            }
        };
        p.setTag(TAG_NIGHT);
        p.onClick = this::cycleNightGlass;

        nightRow = p;
        syncNightRow();
        return p;
    }

    private void syncNightRow() {
        if (nightRow == null) return;
        int d = NightGlass.dim(act), w = NightGlass.warm(act);
        boolean on = d > 0 || w > 0;
        nightRow.sub.setText(on
                ? act.getString(R.string.night_glass_value, d, NightGlass.kelvinFor(w))
                : act.getString(R.string.night_glass_short));
        nightRow.value(ControlCenter.nightPresetLabel(act, d, w));
        updateStatus(QuickActions.gameModeOn(act));
    }

    private void cycleNightGlass() {
        String msg = ControlCenter.nextNightPreset(act);
        syncNightRow();
        host.nightGlassChanged();
        host.hud(R.drawable.ic_moon, msg);
    }

    private void stepNightDim(int delta) {
        int curD = NightGlass.dim(act), curW = NightGlass.warm(act);
        int nextD = NightGlass.clampDim(curD + delta);
        int nextW = nextD == 0 && delta < 0 ? 0 : (curW == 0 && nextD > 0 ? 50 : curW);
        if (nextD == curD && nextW == curW) return;
        NightGlass.set(act, nextD, nextW);
        syncNightRow();
        host.nightGlassChanged();
    }

    private void focusFirst() {
        if (list == null) return;
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (v.isFocusable() && v.requestFocus()) return;
        }
    }

    private Pad gameModeRow(boolean on) {
        Pad p = new SidePane.Row(act, ControlCenter.icon(act, R.drawable.ic_console), act.getString(R.string.game_mode),
                act.getString(R.string.game_mode_short), act.getString(on ? R.string.on : R.string.off), false);
        p.setTag(TAG_GAME);
        p.onClick = this::toggleGameMode;
        return p;
    }

    private Pad actionRow(final QuickActions.Action a) {
        String subText = a.detail != null && !a.detail.isEmpty() ? a.detail : a.target;
        Pad p = new SidePane.Row(act, ControlCenter.icon(act, iconForKind(a.kind)), a.name != null ? a.name : "",
                subText != null && !subText.isEmpty() ? subText : null, "", false);
        p.setTag("act:" + (a.id != null ? a.id : a.name));
        p.onClick = () -> runAction(a);
        return p;
    }

    private Pad companionRow() {
        Pad p = new SidePane.Row(act, ControlCenter.icon(act, R.drawable.ic_phone), act.getString(R.string.open_companion_web), null, "", true);
        p.setTag(TAG_COMPANION);
        p.onClick = host::openCompanion;
        return p;
    }

    private void toggleGameMode() {
        boolean on = QuickActions.toggleGameMode(act);
        rebuild();
        host.gameModeChanged(on);
        host.hud(R.drawable.ic_console, act.getString(on ? R.string.game_mode_on : R.string.game_mode_off));
    }

    private void runAction(final QuickActions.Action a) {
        if (QuickActions.KIND_INPUT.equals(a.kind)) {
            host.openInput(a.target);
            return;
        }
        if (QuickActions.KIND_GAME.equals(a.kind)) {
            toggleGameMode();
            return;
        }
        final String label = a.name != null && !a.name.isEmpty() ? a.name : (a.target != null ? a.target : "");
        host.hud(R.drawable.ic_bolt, QuickActions.KIND_WOL.equals(a.kind)
                ? act.getString(R.string.wol_waking, label) : label);
        QuickActions.trigger(act, a, (ok, message) -> onMain(() -> {
            String msg = message != null && !message.isEmpty() ? message
                    : QuickActions.KIND_WOL.equals(a.kind)
                    ? (ok ? act.getString(R.string.wol_sent, label) : act.getString(R.string.wol_failed))
                    : act.getString(ok ? R.string.webhook_sent : R.string.webhook_failed, label);
            host.hud(ok ? R.drawable.ic_check : R.drawable.ic_info, msg);
        }));
    }

    private static int iconForKind(String kind) {
        if (QuickActions.KIND_WOL.equals(kind)) return R.drawable.ic_power;
        if (QuickActions.KIND_INPUT.equals(kind)) return R.drawable.ic_hdmi;
        if (QuickActions.KIND_GAME.equals(kind)) return R.drawable.ic_console;
        return R.drawable.ic_bolt;
    }

    private void onMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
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

    @Override
    protected void onDetachedFromWindow() {
        hold.stop();
        way.jump(0f);
        main.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }
}

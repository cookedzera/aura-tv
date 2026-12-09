package app.aura.home;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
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
    private final TextView status;
    private final LinearLayout list;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    private Pad nightRow;
    private TextView nightSub, nightPill;
    private GradientDrawable nightPillBg;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes focus. */
    private boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };

    QuickActionsSheet(Context a, Backdrop b, Host h) {
        super(a, b, 26, 0.5f);
        act = a;
        host = h;
        setClipContent(false);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(12));
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setClickable(true);
        col.setFocusable(false);

        TextView title = Ui.text(a, 21, Ui.heavy, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setText(a.getString(R.string.quick_actions));
        col.addView(title);

        status = Ui.text(a, 11, Ui.regular, 0xB3FFFFFF);
        status.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(status);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(18));
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));

        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(4);
        sl.leftMargin = sl.rightMargin = -Ui.dp(10);
        col.addView(scroll, sl);

        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setVisibility(View.GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setContentDescription(a.getString(R.string.quick_actions));
        hold = new GlassFrame.Hold(this, this::focusFirst);
        way = new GlassFrame.Way(this, GlassFrame.sheetAt(this));
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    void open() {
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
        boolean gameOn = QuickActions.gameModeOn(act);
        List<QuickActions.Action> actions = QuickActions.all(act);
        if (actions == null) actions = new ArrayList<>();

        updateStatus(gameOn);

        View focused = list.findFocus();
        Object keep = focused != null && focused.getParent() == list ? focused.getTag() : null;
        list.removeAllViews();

        List<Pad> rows = new ArrayList<>();

        Pad gameRow = gameModeRow(gameOn);
        list.addView(gameRow, rowParams(0));
        rows.add(gameRow);

        Pad ngRow = nightGlassRow();
        list.addView(ngRow, rowParams(6));
        rows.add(ngRow);

        int customCount = 0;
        for (QuickActions.Action a : actions) {
            if (a == null || QuickActions.KIND_GAME.equals(a.kind)) continue;
            Pad r = actionRow(a);
            list.addView(r, rowParams(6));
            rows.add(r);
            customCount++;
        }

        if (customCount == 0) {
            TextView empty = Ui.text(act, 11, Ui.regular, 0x8CFFFFFF);
            empty.setSingleLine(false);
            empty.setMaxLines(3);
            empty.setLineSpacing(Ui.dpf(2), 1f);
            empty.setText(act.getString(R.string.quick_actions_empty));
            empty.setPadding(Ui.dp(6), Ui.dp(10), Ui.dp(6), Ui.dp(6));
            list.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        Pad companionRow = companionRow();
        list.addView(companionRow, rowParams(customCount == 0 ? 4 : 8));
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
        boolean nightOn = NightGlass.active(act);
        if (gameOn && nightOn) {
            status.setText(act.getString(R.string.game_mode_on) + "  ·  " + act.getString(R.string.night_glass));
        } else if (gameOn) {
            status.setText(act.getString(R.string.game_mode_on));
        } else if (nightOn) {
            status.setText(act.getString(R.string.night_glass) + "  ·  "
                    + act.getString(R.string.night_glass_value, NightGlass.dim(act), NightGlass.kelvin(act)));
        } else {
            status.setText(act.getString(R.string.quick_actions_sub));
        }
    }

    private Pad nightGlassRow() {
        Pad p = new Pad(act, null, 15, 0f) {
            @Override
            public boolean onKeyDown(int code, KeyEvent e) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    stepNightDim(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 10 : -10);
                    return true;
                }
                return super.onKeyDown(code, e);
            }
        };
        p.edgeLight = false;
        p.row = true;
        p.setTag(TAG_NIGHT);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));

        ImageView ic = p.tint(ControlCenter.icon(act, R.drawable.ic_moon), 1f);
        row.addView(ic, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));

        LinearLayout textCol = new LinearLayout(act);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(act.getString(R.string.night_glass));
        name.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(name);
        TextView sub = p.tint(Ui.text(act, 10, Ui.regular, 0xFFFFFFFF), 0.7f);
        sub.setSingleLine(false);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(2);
        textCol.addView(sub, sl);

        LinearLayout.LayoutParams tcl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcl.leftMargin = Ui.dp(10);
        tcl.rightMargin = Ui.dp(10);
        row.addView(textCol, tcl);

        TextView pill = Ui.text(act, 10, Ui.bold, 0xFFFFFFFF);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(Ui.dpf(999));
        pill.setBackground(pillBg);
        row.addView(pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        p.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.onClick = this::cycleNightGlass;

        nightRow = p;
        nightSub = sub;
        nightPill = pill;
        nightPillBg = pillBg;
        p.fillListener = f -> syncNightPillColors(f);
        syncNightRow();
        return p;
    }

    private void syncNightPillColors(float focus) {
        if (nightPill == null || nightPillBg == null) return;
        boolean on = NightGlass.active(act);
        if (on) {
            nightPillBg.setColor(AMBER);
            nightPill.setTextColor(0xFF1A1205);
        } else {
            nightPillBg.setColor(Ui.mix(0x24FFFFFF, 0x1A000000, focus));
            nightPill.setTextColor(Ui.mix(0xBFFFFFFF, 0xD915171B, focus));
        }
    }

    private void syncNightRow() {
        if (nightRow == null || nightSub == null || nightPill == null) return;
        int d = NightGlass.dim(act), w = NightGlass.warm(act);
        boolean on = d > 0 || w > 0;
        nightRow.plainColor = on ? 0x2BFF9F0A : 0x16FFFFFF;
        nightSub.setText(on
                ? act.getString(R.string.night_glass_value, d, NightGlass.kelvinFor(w))
                : act.getString(R.string.night_glass_sub));
        nightPill.setText(ControlCenter.nightPresetLabel(act, d, w).toUpperCase(java.util.Locale.getDefault()));
        syncNightPillColors(nightRow.highlight);
        nightRow.invalidate();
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
        for (int i = 0; i < list.getChildCount(); i++) {
            View v = list.getChildAt(i);
            if (v.isFocusable() && v.requestFocus()) return;
        }
    }

    private static LinearLayout.LayoutParams rowParams(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (topDp > 0) p.topMargin = Ui.dp(topDp);
        return p;
    }

    private Pad gameModeRow(boolean on) {
        Pad p = new Pad(act, null, 15, 0f);
        p.plainColor = on ? 0x2B30D158 : 0x16FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag(TAG_GAME);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));

        ImageView ic = p.tint(ControlCenter.icon(act, R.drawable.ic_console), 1f);
        row.addView(ic, new LinearLayout.LayoutParams(Ui.dp(18), Ui.dp(18)));

        LinearLayout textCol = new LinearLayout(act);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(act.getString(R.string.game_mode));
        name.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(name);
        TextView sub = p.tint(Ui.text(act, 10, Ui.regular, 0xFFFFFFFF), 0.7f);
        sub.setSingleLine(false);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setText(act.getString(R.string.game_mode_sub));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(2);
        textCol.addView(sub, sl);

        LinearLayout.LayoutParams tcl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcl.leftMargin = Ui.dp(10);
        tcl.rightMargin = Ui.dp(10);
        row.addView(textCol, tcl);

        TextView pill = Ui.text(act, 10, Ui.bold, 0xFFFFFFFF);
        pill.setText((on ? act.getString(R.string.on) : act.getString(R.string.off)).toUpperCase(java.util.Locale.getDefault()));
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        final GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(Ui.dpf(999));
        pillBg.setColor(on ? GREEN : 0x24FFFFFF);
        pill.setBackground(pillBg);
        if (!on) {
            p.tint(pill, 0.75f);
            p.fillListener = f -> pillBg.setColor(Ui.mix(0x24FFFFFF, 0x1A000000, f));
        }
        row.addView(pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        p.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.onClick = this::toggleGameMode;
        return p;
    }

    private Pad actionRow(final QuickActions.Action a) {
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag("act:" + (a.id != null ? a.id : a.name));

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(12), Ui.dp(9), Ui.dp(12), Ui.dp(9));

        ImageView ic = p.tint(ControlCenter.icon(act, iconForKind(a.kind)), 0.92f);
        row.addView(ic, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));

        LinearLayout textCol = new LinearLayout(act);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(a.name != null ? a.name : "");
        name.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(name);

        String subText = a.detail != null && !a.detail.isEmpty() ? a.detail : a.target;
        if (subText != null && !subText.isEmpty()) {
            TextView sub = p.tint(Ui.text(act, 10, Ui.regular, 0xFFFFFFFF), 0.65f);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setText(subText);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sl.topMargin = Ui.dp(1);
            textCol.addView(sub, sl);
        }

        LinearLayout.LayoutParams tcl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcl.leftMargin = Ui.dp(10);
        tcl.rightMargin = Ui.dp(8);
        row.addView(textCol, tcl);

        String tag = tagForKind(a.kind);
        if (!tag.isEmpty()) {
            TextView t = p.tint(Ui.caps(act, 6.5f, 0xFFFFFFFF, 0.2f), 0.6f);
            t.setShadowLayer(0, 0, 0, 0);
            t.setText(tag);
            row.addView(t);
        }

        p.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        p.onClick = () -> runAction(a);
        return p;
    }

    private Pad companionRow() {
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag(TAG_COMPANION);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(12), Ui.dp(9), Ui.dp(12), Ui.dp(9));

        ImageView ic = p.tint(ControlCenter.icon(act, R.drawable.ic_phone), 0.9f);
        row.addView(ic, new LinearLayout.LayoutParams(Ui.dp(17), Ui.dp(17)));

        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 0.95f);
        name.setText(act.getString(R.string.open_companion_web));
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nl.leftMargin = Ui.dp(10);
        row.addView(name, nl);

        ImageView chev = p.tint(ControlCenter.icon(act, R.drawable.ic_chevron), 0.55f);
        row.addView(chev, new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14)));

        p.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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

    private String tagForKind(String kind) {
        if (QuickActions.KIND_WOL.equals(kind)) return act.getString(R.string.qa_tag_wake);
        if (QuickActions.KIND_WEBHOOK.equals(kind)) return act.getString(R.string.qa_tag_shortcut);
        if (QuickActions.KIND_INPUT.equals(kind)) return act.getString(R.string.qa_tag_input);
        return "";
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

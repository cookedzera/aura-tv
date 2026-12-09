package app.aura.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating tvOS multi-select action bar shown at top-center while organizing multiple apps:
 * displays the live selection count alongside four glass action pills (Add to folder, Pin to dock,
 * Hide, Done) with a horizontal D-pad focus chain and clean downward return to the app grid.
 */
final class BatchBar extends GlassFrame {
    interface Listener {
        void toFolder();

        void pinDock();

        void hideSelected();

        void done();
    }

    private static final int GREEN = 0xFF34C77B;

    final TextView count;
    final Pad folderBtn, dockBtn, hideBtn, doneBtn;
    private final TextView dockText;
    private final GlassFrame.Way way;
    private boolean open;
    private final Runnable gone = () -> {
        if (!open) setVisibility(View.GONE);
    };

    BatchBar(Context c, Backdrop backdrop, Listener listener) {
        super(c, backdrop, 22, 0.55f);
        if (backdrop == null) plainColor = Ui.GLASS_OVERLAY;
        setClipContent(false);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(8), Ui.dp(6));

        View dot = new View(c);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(GREEN);
        dot.setBackground(dotBg);
        row.addView(dot, new LinearLayout.LayoutParams(Ui.dp(8), Ui.dp(8)));

        count = Ui.text(c, 14, Ui.bold, 0xFFFFFFFF);
        Ui.tabular(count);
        count.setSingleLine(true);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.leftMargin = Ui.dp(8);
        cl.rightMargin = Ui.dp(14);
        row.addView(count, cl);

        View div = Ui.rule(c, 0x33FFFFFF);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.hair(), Ui.dp(18));
        dl.rightMargin = Ui.dp(10);
        row.addView(div, dl);

        TextView[] holder = new TextView[1];
        folderBtn = pill(c, R.drawable.ic_add, R.string.batch_folder, false, null, () -> {
            if (listener != null) listener.toFolder();
        });
        dockBtn = pill(c, R.drawable.ic_star, R.string.batch_dock, false, holder, () -> {
            if (listener != null) listener.pinDock();
        });
        dockText = holder[0];
        hideBtn = pill(c, R.drawable.ic_hide, R.string.batch_hide, false, null, () -> {
            if (listener != null) listener.hideSelected();
        });
        doneBtn = pill(c, R.drawable.ic_check, R.string.batch_done, true, null, () -> {
            if (listener != null) listener.done();
        });

        Pad[] pills = {folderBtn, dockBtn, hideBtn, doneBtn};
        for (int i = 0; i < pills.length; i++) {
            Pad p = pills[i];
            p.setId(View.generateViewId());
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(34));
            if (i > 0) pl.leftMargin = Ui.dp(6);
            row.addView(p, pl);
        }
        for (int i = 0; i < pills.length; i++) {
            Pad p = pills[i];
            int self = p.getId();
            p.setNextFocusLeftId(i == 0 ? self : pills[i - 1].getId());
            p.setNextFocusRightId(i == pills.length - 1 ? self : pills[i + 1].getId());
            p.setNextFocusUpId(self);
        }

        addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setCount(0);

        way = new GlassFrame.Way(this, p -> {
            setAlpha(Ui.clamp(p, 0f, 1f));
            boolean calm = Ui.calm();
            setTranslationY(calm ? 0f : -Ui.dpf(18) * (1f - p));
            float s = calm ? 1f : 0.94f + 0.06f * p;
            setScaleX(s);
            setScaleY(s);
        });
        setVisibility(View.GONE);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        way.jump(0f);
    }

    /** Standard top-center placement for the floating multi-select bar. */
    static FrameLayout.LayoutParams barParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Ui.dp(22);
        return lp;
    }

    private static Pad pill(Context c, int iconRes, int labelRes, boolean primary, TextView[] labelOut, Runnable onClick) {
        Pad p = new Pad(c, null, 17, 0f);
        p.plainColor = primary ? 0x3834C77B : 0x1EFFFFFF;
        p.edgeLight = false;
        p.focusScale = 1.06f;
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(12), 0, Ui.dp(14), 0);
        ImageView ic = p.tint(ControlCenter.icon(c, iconRes), 0.95f);
        r.addView(ic, new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15)));
        TextView t = p.tint(Ui.text(c, 12.5f, Ui.semibold, 0xFFFFFFFF), 0.95f);
        t.setText(labelRes);
        t.setSingleLine(true);
        t.setMaxWidth(Ui.dp(130));
        Ui.shrinkToWidth(t, 10f);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.leftMargin = Ui.dp(7);
        r.addView(t, tl);
        if (labelOut != null) labelOut[0] = t;
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = onClick;
        return p;
    }

    void setCount(int n) {
        int clamped = Math.max(0, n);
        count.setText(getContext().getString(R.string.n_selected, clamped));
        float a = clamped == 0 ? 0.45f : 1f;
        folderBtn.setAlpha(a);
        dockBtn.setAlpha(a);
        hideBtn.setAlpha(a);
    }

    void setDockLabel(int resId) {
        dockText.setText(resId);
    }

    @Override
    public void setNextFocusDownId(int id) {
        super.setNextFocusDownId(id);
        folderBtn.setNextFocusDownId(id);
        dockBtn.setNextFocusDownId(id);
        hideBtn.setNextFocusDownId(id);
        doneBtn.setNextFocusDownId(id);
    }

    void show(int n) {
        setCount(n);
        open = true;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(View.VISIBLE);
        way.in(Ui.LOW_SHEET_IN, null);
        announceForAccessibility(count.getText());
    }

    void hide() {
        if (!open && getVisibility() != View.VISIBLE) return;
        open = false;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        way.out(gone);
    }

    boolean isOpen() {
        return open && getVisibility() == View.VISIBLE;
    }

    boolean focusFirst() {
        return isOpen() && folderBtn.requestFocus();
    }

    int firstId() {
        return folderBtn.getId();
    }

    @Override
    protected void onDetachedFromWindow() {
        way.jump(open ? 1f : 0f);
        super.onDetachedFromWindow();
    }
}

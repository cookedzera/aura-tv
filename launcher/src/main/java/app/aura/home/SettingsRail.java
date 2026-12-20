package app.aura.home;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The left side stays put while the user browses a category or changes one of its options. */
final class SettingsRail extends LinearLayout {
    enum Group {
        HOME(R.string.home_screen, R.drawable.ic_home),
        APPS(R.string.settings_apps_widgets, R.drawable.ic_apps),
        PERSONAL(R.string.settings_profile_weather, R.drawable.ic_person),
        REMOTE(R.string.settings_remote_devices, R.drawable.ic_tune),
        DISPLAY(R.string.settings_view_speed, R.drawable.ic_sparkle),
        TV(R.string.settings_tv, R.drawable.ic_av),
        AURA(R.string.settings_about, R.drawable.ic_info);

        final int title, glyph;

        Group(int title, int glyph) {
            this.title = title;
            this.glyph = glyph;
        }
    }

    interface Host {
        void select(Group group);
        void enter();
    }

    private static int color(Group g) {
        switch (g) {
            case HOME: return 0xffe58437;
            case APPS: return 0xff357eea;
            case PERSONAL: return 0xff9662da;
            case REMOTE: return 0xff1aa582;
            case DISPLAY: return 0xffd55479;
            case TV: return 0xff5e68d6;
            default: return 0xff697285;
        }
    }

    private final Pad[] buttons = new Pad[Group.values().length];
    private final Horizon.Mark mark;
    private final View[] indicators = new View[buttons.length];
    private final FrameLayout footer;
    private final SettingsStylePreview layout;
    private final Host host;
    private Group active;
    private Card sample;
    private AppRepo.App app;
    private int shownStyle = -1;

    SettingsRail(Context context, SettingsStylePreview preview, Host host) {
        super(context);
        this.host = host;
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        LinearLayout mast = new LinearLayout(context);
        mast.setGravity(Gravity.CENTER_VERTICAL);
        mark = new Horizon.Mark(context);
        mast.addView(mark, new LayoutParams(Ui.dp(36), Ui.dp(36)));
        TextView title = Ui.text(context, 30, Ui.semibold, Ui.IVORY);
        title.setText(R.string.settings);
        title.setLetterSpacing(-.035f);
        title.setPadding(Ui.dp(12), 0, 0, 0);
        title.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(title, 18);
        mast.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        int available = Ui.screenHdp - Ui.insetTop - Ui.insetBottom - Math.round(2 * Ui.TEXT_SAFE_Y);
        boolean shortPanel = available < 358;
        LayoutParams top = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(shortPanel ? 36 : 48));
        top.bottomMargin = Ui.dp(shortPanel ? 4 : 12);
        addView(mast, top);

        for (Group g : Group.values()) {
            Pad p = new Pad(context, null, 14, 0);
            p.quickFocus();
            p.setTag(g);
            p.focusScale = 1.025f;
            p.plainColor = 0;
            p.edgeLight = Ui.highContrast;
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(9), 0, Ui.dp(10), 0);
            android.widget.ImageView glyph = ControlCenter.icon(context, g.glyph);
            int badge = shortPanel ? 22 : 27;
            AuraVista.badge(glyph, color(g), shortPanel ? 4 : 5, shortPanel ? 6 : 8);
            row.addView(glyph, new LayoutParams(Ui.dp(badge), Ui.dp(badge)));
            TextView name = p.tint(Ui.text(context, 15, Ui.medium, Ui.IVORY), .95f);
            name.setText(g.title);
            name.setPadding(Ui.dp(13), 0, 0, 0);
            name.setEllipsize(TextUtils.TruncateAt.END);
            Ui.shrinkToWidth(name, 11);
            row.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            android.widget.ImageView arrow = p.tint(ControlCenter.icon(context, R.drawable.ic_chevron), .8f);
            arrow.setVisibility(INVISIBLE);
            arrow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            indicators[g.ordinal()] = arrow;
            row.addView(arrow, new LayoutParams(Ui.dp(15), Ui.dp(15)));
            p.addView(row, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            p.setOnFocusChangeListener((v, focused) -> {
                if (focused) host.select(g);
            });
            p.onClick = () -> {
                host.select(g);
                host.enter();
            };
            buttons[g.ordinal()] = p;
            LayoutParams slot = new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
            slot.bottomMargin = Ui.dp(shortPanel ? 2 : 4);
            addView(p, slot);
        }
        footer = new FrameLayout(context);
        int height = Math.max(32, Math.min(104, available - 318));
        addView(footer, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(height)));
        layout = preview;
        int width = Math.max(1, Math.round((height - 10) * 2.35f));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(width), Ui.dp(height - 10), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        footer.addView(preview, lp);
    }

    void select(Group group) {
        if (active != null && active != group) {
            Pad old = buttons[active.ordinal()];
            old.setSelected(false);
            indicators[active.ordinal()].setVisibility(INVISIBLE);
            old.plainColor = 0;
            old.invalidate();
        }
        active = group;
        Pad p = buttons[group.ordinal()];
        p.setSelected(true);
        indicators[group.ordinal()].setVisibility(VISIBLE);
        p.plainColor = 0x21ffffff;
        p.invalidate();
        mark.invalidate();
    }

    void focusGroup() {
        buttons[active.ordinal()].requestFocus();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (!Pad.isArrow(key)) return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && event.getRepeatCount() == 0) host.enter();
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                int index = active.ordinal() + (key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                if (index >= 0 && index < buttons.length) buttons[index].requestFocus();
            }
        }
        return true;
    }

    void guide(boolean showLayout) {
        if (sample != null) sample.setVisibility(GONE);
        layout.setVisibility(showLayout ? VISIBLE : GONE);
        layout.invalidate();
        if (showLayout) layout.show(Prefs.tvos(getContext()));
    }

    /** Repaint one example from resident artwork; never reload a package or rebuild Home to preview. */
    void preview(int index, SettingsPanel.Host data) {
        layout.setVisibility(GONE);
        if (sample == null) {
            app = sampleApp(data);
            sample = new Card(getContext(), null, app.color, 12);
            sample.setFocusable(false);
            sample.setClickable(false);
            sample.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int height = Math.min(Ui.dp(86), footer.getLayoutParams().height - Ui.dp(4));
            footer.addView(sample, new FrameLayout.LayoutParams(Math.round(height * 16f / 9f), height, Gravity.CENTER));
        }
        sample.setVisibility(VISIBLE);
        if (index == shownStyle && sample.art() != null) return;
        shownStyle = index;
        String style = Prefs.TILE_STYLES[index];
        sample.tvos = "tvos".equals(style);
        sample.glass = "glass".equals(style) ? data.backdrop() : null;
        sample.setLightHomeGlass(Prefs.lightHomeGlass(getContext()));
        sample.repaint(Tiles.forStyle(app, style));
    }

    private AppRepo.App sampleApp(SettingsPanel.Host data) {
        AppRepo.App copy = new AppRepo.App();
        java.util.Set<String> hidden = Prefs.hidden(getContext());
        for (AppRepo.App a : data.apps()) {
            if (a.icon == null || a.pkg == null || hidden.contains(a.pkg)) continue;
            copy.pkg = a.pkg;
            copy.label = a.label;
            copy.color = a.color;
            copy.icon = a.icon;
            copy.banner = a.banner;
            return copy;
        }
        copy.pkg = getContext().getPackageName();
        copy.label = "Aura";
        copy.color = 0xff5577ad;
        copy.icon = getContext().getDrawable(R.drawable.ic_wave);
        return copy;
    }

    void releasePreview() {
        if (sample != null) {
            footer.removeView(sample);
            sample.release();
        }
        sample = null;
        app = null;
        shownStyle = -1;
    }
}

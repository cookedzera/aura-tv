package app.aura.home;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The first time Aura opens on a TV: a short welcome on frosted glass over the photograph. A style
 * for the home screen (Aura's own, or tvOS's dock), each drawn small; a look for the tiles, shown
 * with your own apps; then the features, each with a small live preview, on
 * or off; then three things worth knowing. Every choice applies at once and can be changed later
 * in Settings. Where Android keeps Home for its own launcher (Google TV, Fire TV), two more pages
 * hand it to Aura: set up on the TV itself through USB debugging, or from a computer. Built only
 * when shown, and let go of when done.
 */
final class Welcome extends FrameLayout {
    interface Host {
        /** A few installed apps, for showing the tile looks with real art. */
        List<AppRepo.App> sample();

        void applied(String what);

        void done();

        /** What happened when asked to make Aura home, or what to do next. */
        void homeHint(String text);
    }

    /** Pref key, preview, what to refresh; with its label and what it does from FEATURE_WORDS. */
    private static final String[][] FEATURES = {
            {Prefs.TOP_SHELF, "shelf", "shelf"},
            {Prefs.PARALLAX, "parallax", "parallax"},
            {Prefs.STACK_AUTO, "stack", "stack"},
            {Prefs.WEATHER, "weather", "weather"},
            {Prefs.DAILY, "daily", "daily"},
            {Prefs.PICKS, "picks", "picks"},
    };
    private static final int[][] FEATURE_WORDS = {
            {R.string.app_cards, R.string.welcome_shelf},
            {R.string.parallax_icons, R.string.welcome_parallax},
            {R.string.smart_stack, R.string.welcome_stack},
            {R.string.weather, R.string.welcome_weather},
            {R.string.fresh_hd_photographs, R.string.welcome_daily},
            {R.string.tonights_pick, R.string.welcome_picks},
    };
    private static final int[] LOOK_LINES = {R.string.look_tvos, R.string.look_glass, R.string.look_vivid, R.string.look_midnight, R.string.look_original};

    private final Activity act;
    private final Backdrop backdrop;
    private final Host host;
    private final FrameLayout stage;
    private final LinearLayout dots;
    private final List<String[]> features = new ArrayList<>();
    private View pageView;
    private int page = -1;
    /** True when "Keep the defaults" jumped straight to the last page, past the look pages. */
    private boolean skipped;

    // the page's focusable things, moved through by hand
    private final List<View> targets = new ArrayList<>();
    private final List<Runnable> actions = new ArrayList<>();
    private int at;
    private boolean horizontal;
    private Preview preview;
    private TextView about;

    Welcome(Activity a, Backdrop b, Host h) {
        super(a);
        act = a;
        backdrop = b;
        host = h;
        // pref key, label, what it does, preview, what to refresh
        for (int i = 0; i < FEATURES.length; i++) {
            String[] f = FEATURES[i];
            features.add(new String[]{f[0], a.getString(FEATURE_WORDS[i][0]), a.getString(FEATURE_WORDS[i][1]), f[1], f[2]});
        }
        GlassFrame veil = new GlassFrame(a, b, 0, 0.62f);
        veil.edgeLight = false;
        addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage = new FrameLayout(a);
        stage.setClipChildren(false);
        addView(stage, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dots = new LinearLayout(a);
        dots.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 5; i++) {
            View d = new View(a);
            d.setBackground(pill(0xFFFFFFFF, 3));
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(6), Ui.dp(6));
            dl.leftMargin = dl.rightMargin = Ui.dp(4);
            dots.addView(d, dl);
        }
        LayoutParams dl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dl.bottomMargin = Ui.dp(34);
        addView(dots, dl);
    }

    /** Only on a fresh install, never after an update: the first install and the last one are the same moment. */
    static boolean due(Context c) {
        if (Prefs.device(c).getBoolean("welcomed", false)) return false;
        if (Updater.justInstalled(c)) return true;
        Prefs.device(c).edit().putBoolean("welcomed", true).apply();
        return false;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE && page >= 0;
    }

    void open() {
        open(0);
    }

    /** Opened on page {@code start}: 4 is "Make Aura your home", for a TV that said yes and kept Home. */
    void open(int start) {
        setVisibility(VISIBLE);
        setAlpha(0f);
        animate().alpha(1f).setDuration(700).setStartDelay(0).setInterpolator(Ui.SOFT).start();
        // Android restarted Aura as setup finished: straight back to say it's done
        if (Prefs.device(act).getBoolean("welcome_resume", false)) {
            Prefs.device(act).edit().remove("welcome_resume").apply();
            setupDone = true;
            show(5, 0);
            post(() -> finishSetup(null));
            return;
        }
        show(start, 0);
    }

    private void finish() {
        Prefs.device(act).edit().putBoolean("welcomed", true).apply();
        removeCallbacks(poll);
        if (pairDrop != null) {
            pairDrop.stop();
            pairDrop = null;
        }
        page = -1;
        if (preview != null) preview.stop();
        animate().alpha(0f).setDuration(420).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            setVisibility(GONE);
            stage.removeAllViews();
            host.done();
        }).start();
    }

    // ---- keys --------------------------------------------------------------------------------

    /** Everything while it's open: arrows move, OK acts, Back goes a step back. */
    boolean key(int code) {
        if (page < 0) return true;
        if (Pad.isBack(code)) {
            // the two ways of setting Home up lead back to the choice between them
            if (setupBusy || retireBusy) return true;
            // "Keep the defaults" skipped the look pages: Back from the last page goes to the first, not to one never shown
            if (page > 0) show(page == 7 || page == 9 ? 5 : page == 5 || page == 6 ? 4 : page == 8 ? 0 : page == 1 ? 8
                    : page == 3 && skipped ? 0 : page - 1, -1);
            return true;
        }
        if (Pad.isConfirm(code)) {
            if (at < actions.size()) actions.get(at).run();
            return true;
        }
        int step = 0;
        if (horizontal) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) step = -1;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) step = 1;
        } else {
            if (code == KeyEvent.KEYCODE_DPAD_UP) step = -1;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) step = 1;
        }
        if (step != 0) focus(Math.max(0, Math.min(targets.size() - 1, at + step)));
        return true;
    }

    private void focus(int i) {
        if (targets.isEmpty()) return;
        at = i;
        targets.get(i).requestFocus();
        if (page == 2 && i < features.size()) {
            String[] f = features.get(i);
            about.setText(f[2]);
            preview.show(f[3]);
        }
    }

    // ---- pages -------------------------------------------------------------------------------

    /** Slides to page {@code p}: forward from the right, back from the left. */
    private void show(int p, int dir) {
        View old = pageView;
        if (old != null) {
            old.animate().alpha(0f).translationX(Ui.reduceMotion ? 0f : -dir * Ui.dp(48)).setDuration(260).setStartDelay(0).setInterpolator(Ui.SOFT)
                    .withEndAction(() -> stage.removeView(old)).start();
        }
        if (preview != null) preview.stop();
        page = p;
        targets.clear();
        actions.clear();
        preview = null;
        removeCallbacks(poll);
        if (p != 7 && pairDrop != null) {
            pairDrop.stop();
            pairDrop = null;
        }
        View v = p == 0 ? hello() : p == 1 ? look() : p == 2 ? choices() : p == 3 ? ready() : p == 4 ? homeWays() : p == 5 ? onTv()
                : p == 6 ? fromPc() : p == 8 ? style() : p == 9 ? retireAsk() : wireless();
        if (p == 5 || p == 6) postDelayed(poll, 1200);
        pageView = v;
        stage.addView(v, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.setAlpha(0f);
        v.setTranslationX(Ui.reduceMotion ? 0f : dir * Ui.dp(64));
        v.animate().alpha(1f).translationX(0f).setDuration(Ui.reduceMotion ? 220 : 620).setStartDelay(old != null ? 140 : 300).setInterpolator(Ui.EMPHASIZED).start();
        for (int i = 0; i < dots.getChildCount(); i++) {
            View d = dots.getChildAt(i);
            LinearLayout.LayoutParams dl = (LinearLayout.LayoutParams) d.getLayoutParams();
            // the style is one step; the Home setup pages belong to the last step
            boolean here = i == (p == 8 ? 1 : p == 0 ? 0 : Math.min(p, 3) + 1);
            dl.width = Ui.dp(here ? 20 : 6);
            d.setLayoutParams(dl);
            d.setAlpha(here ? 0.95f : 0.35f);
        }
        int start = p == 1 ? Math.max(0, java.util.Arrays.asList(Prefs.TILE_STYLES).indexOf(Prefs.tileStyle(act))) : p == 5 ? setupStart()
                : p == 8 && Prefs.tvos(act) ? 1 : 0;
        v.post(() -> focus(Math.min(start, targets.size() - 1)));
    }

    private View hello() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        TextView kicker = Ui.caps(act, 8, 0xB3FFFFFF, 0.4f);
        kicker.setText("AURA");
        col.addView(kicker, wrap(0));
        TextView title = Ui.text(act, 64, Ui.heavy, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setLetterSpacing(-0.045f);
        title.setText(act.getString(R.string.welcome_home));
        col.addView(title, wrap(6));
        TextView body = Ui.text(act, 16, Ui.regular, 0xCCFFFFFF);
        body.setSingleLine(false);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setMaxWidth(Ui.dp(Ui.clampW(520)));
        body.setLineSpacing(Ui.dpf(4), 1f);
        body.setText(act.getString(R.string.a_calm_quick_home_for));
        col.addView(body, wrap(14));
        LinearLayout buttons = new LinearLayout(act);
        buttons.addView(button(act.getString(R.string.get_started), true, () -> {
            skipped = false;
            show(8, 1);
        }), wrap(0));
        LinearLayout.LayoutParams sl = wrap(0);
        sl.leftMargin = Ui.dp(14);
        // keeping the defaults still passes by the Home button, where Android won't hand Home over itself
        buttons.addView(button(act.getString(R.string.keep_the_defaults), false, () -> {
            skipped = true;
            if (HomeRole.needsSetup(act)) show(3, 1);
            else finish();
        }), sl);
        col.addView(buttons, wrap(40));
        horizontal = true;
        return centred(col);
    }

    /** Aura's own home screen, or Apple TV's: each drawn small, with what it's like. */
    private View style() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        col.addView(kicker(act.getString(R.string.step_1_of_3)), wrap(0));
        col.addView(title(act.getString(R.string.choose_a_style)), wrap(6));
        col.addView(line(act.getString(R.string.two_ways_to_lay_out)), wrap(8));
        LinearLayout row = new LinearLayout(act);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        String[][] styles = {
                {"aura", "Aura", act.getString(R.string.style_aura_about)},
                {"tvos", "tvOS", act.getString(R.string.style_tvos_about)},
        };
        boolean tvos = Prefs.tvos(act);
        for (String[] st : styles) {
            boolean mine = st[0].equals("tvos") == tvos;
            LinearLayout item = column(Gravity.CENTER_HORIZONTAL);
            item.setClipChildren(false);
            int cardW = Ui.isCompact() ? Math.min(260, (Ui.clampW(640) - 32) / 2) : 304;
            int cardH = Math.round(cardW * 171f / 304f);
            StyleCard card = new StyleCard(act, st[0].equals("tvos"));
            item.addView(card, new LinearLayout.LayoutParams(Ui.dp(cardW), Ui.dp(cardH)));
            TextView name = Ui.text(act, 17, Ui.semibold, 0xFFFFFFFF);
            name.setText((mine ? "✓  " : "") + act.getString(R.string.name_style, st[1]));
            item.addView(name, wrap(20));
            TextView sub = Ui.text(act, 12, Ui.regular, 0x99FFFFFF);
            sub.setSingleLine(false);
            sub.setMaxLines(3);
            sub.setMinLines(2);
            sub.setGravity(Gravity.CENTER_HORIZONTAL);
            sub.setLineSpacing(Ui.dpf(2), 1f);
            sub.setMaxWidth(Ui.dp(Math.min(300, cardW)));
            sub.setText(st[2]);
            item.addView(sub, wrap(5));
            LinearLayout.LayoutParams il = wrap(0);
            il.leftMargin = il.rightMargin = Ui.dp(16);
            row.addView(item, il);
            final Runnable pick = () -> {
                Prefs.setLayout(act, st[0]);
                host.applied("layout");
                show(1, 1);
            };
            card.setOnClickListener(v -> {
                int idx = targets.indexOf(card);
                if (idx >= 0) at = idx;
                pick.run();
            });
            targets.add(card);
            actions.add(pick);
        }
        col.addView(row, wrap(34));
        horizontal = true;
        return centred(col);
    }

    private View look() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        col.addView(kicker(act.getString(R.string.step_2_of_3)), wrap(0));
        col.addView(title(act.getString(R.string.choose_a_look)), wrap(6));
        col.addView(line(act.getString(R.string.how_your_apps_sit_on)), wrap(8));
        LinearLayout row = new LinearLayout(act);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        List<AppRepo.App> apps = host.sample();
        AppRepo.App app = apps.isEmpty() ? null : apps.get(0);
        String current = Prefs.tileStyle(act);
        for (int i = 0; i < Prefs.TILE_STYLES.length; i++) {
            String style = Prefs.TILE_STYLES[i];
            LinearLayout item = column(Gravity.CENTER_HORIZONTAL);
            item.setClipChildren(false);
            View tile;
            if (app != null) {
                Tiles.Painter art = Tiles.forStyle(app, style);
                Card card = new Card(act, art, app.color, 14);
                card.setContentDescription(app.label);
                card.tvos = style.equals("tvos");
                card.setGrowRoom(9f);
                if (style.equals("glass")) card.glass = backdrop;
                tile = card;
            } else {
                tile = new View(act);
                tile.setFocusable(true);
                tile.setBackground(pill(0x33FFFFFF, 14));
            }
            int tileW = Ui.isCompact() ? Math.min(152, Math.max(92, (Ui.clampW(850) - 90) / 5)) : 152;
            int tileH = Math.round(tileW * 86f / 152f);
            item.addView(tile, new LinearLayout.LayoutParams(Ui.dp(tileW), Ui.dp(tileH)));
            TextView name = Ui.text(act, 15, Ui.semibold, 0xFFFFFFFF);
            name.setText((style.equals(current) ? "✓  " : "") + act.getString(Prefs.TILE_SHORT_NAMES[i]));
            item.addView(name, wrap(20));
            TextView sub = Ui.text(act, 11.5f, Ui.regular, 0x99FFFFFF);
            sub.setText(LOOK_LINES[i]);
            item.addView(sub, wrap(3));
            LinearLayout.LayoutParams il = wrap(0);
            il.leftMargin = il.rightMargin = Ui.dp(9);
            row.addView(item, il);
            final Runnable pick = () -> {
                Prefs.of(act).edit().putString(Prefs.TILE_STYLE, style).apply();
                host.applied("tiles");
                show(2, 1);
            };
            tile.setOnClickListener(v -> {
                int idx = targets.indexOf(tile);
                if (idx >= 0) at = idx;
                pick.run();
            });
            targets.add(tile);
            actions.add(pick);
        }
        col.addView(row, wrap(40));
        horizontal = true;
        return centred(col);
    }

    private View choices() {
        FrameLayout f = new FrameLayout(act);
        LinearLayout left = column(Gravity.START);
        left.addView(kicker(act.getString(R.string.step_3_of_3)), wrap(0));
        left.addView(title(act.getString(R.string.make_it_yours)), wrap(6));
        int boxDp = Ui.clampW(360);
        if (Ui.isCompact()) boxDp = Math.min(boxDp, Math.max(200, (Ui.clampW(640) - 36) / 2));
        FrameLayout box = new FrameLayout(act);
        GradientDrawable boxBg = pill(0x520B0D12, 18);
        boxBg.setStroke(Ui.hair(), 0x29FFFFFF);
        box.setBackground(boxBg);
        box.setClipToOutline(true);
        preview = new Preview(act);
        box.addView(preview, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.dp(boxDp), Ui.dp(Math.round(boxDp * 203f / 360f)));
        bl.topMargin = Ui.dp(22);
        left.addView(box, bl);
        about = Ui.text(act, 14, Ui.regular, 0xCCFFFFFF);
        about.setSingleLine(false);
        about.setMaxLines(3);
        about.setMaxWidth(Ui.dp(boxDp));
        about.setLineSpacing(Ui.dpf(3), 1f);
        about.setMinLines(2);
        left.addView(about, wrap(16));
        int sideMargin = Ui.isCompact() ? Ui.dp(24) : Ui.dp(96);
        LayoutParams ll = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        ll.leftMargin = sideMargin;
        f.addView(left, ll);

        LinearLayout list = column(Gravity.START);
        for (String[] feature : features) {
            Row r = new Row(act, feature[1]);
            r.set(Prefs.on(act, feature[0]));
            list.addView(r, rowLp());
            final int fi = targets.size();
            final Runnable toggle = () -> {
                boolean on = !Prefs.on(act, feature[0]);
                Prefs.set(act, feature[0], on);
                r.set(on);
                host.applied(feature[4]);
                preview.show(feature[3]);
            };
            r.setOnClickListener(v -> {
                at = fi;
                about.setText(feature[2]);
                toggle.run();
            });
            targets.add(r);
            actions.add(toggle);
        }
        Row next = new Row(act, act.getString(R.string.continue_word));
        next.arrow();
        LinearLayout.LayoutParams nl = rowLp();
        nl.topMargin = Ui.dp(14);
        list.addView(next, nl);
        final Runnable cont = () -> show(3, 1);
        next.setOnClickListener(v -> {
            int idx = targets.indexOf(next);
            if (idx >= 0) at = idx;
            cont.run();
        });
        targets.add(next);
        actions.add(cont);
        LayoutParams rl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        rl.rightMargin = sideMargin;
        f.addView(list, rl);
        horizontal = false;
        return f;
    }

    private View ready() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        col.addView(title(act.getString(R.string.youre_all_set)), wrap(0));
        col.addView(line(act.getString(R.string.three_things_worth_knowing)), wrap(8));
        LinearLayout tips = column(Gravity.START);
        tips.addView(tip(act.getString(R.string.home_2), act.getString(R.string.your_recent_apps_side_by)), wrap(0));
        tips.addView(tip(act.getString(R.string.hold_ok), act.getString(R.string.move_an_app_hide_it)), wrap(14));
        tips.addView(tip(act.getString(R.string.menu), act.getString(R.string.control_center_wi_fi_sound)), wrap(14));
        col.addView(tips, wrap(34));
        if (HomeRole.held(act)) {
            col.addView(button(act.getString(R.string.start_watching), true, this::finish), wrap(40));
        } else {
            // the Home button still opens the old home screen: Android asks once, on the screen. Where
            // it keeps Home for its own launcher (Google TV), the next page sets Aura's Home button up
            LinearLayout buttons = new LinearLayout(act);
            buttons.addView(button(act.getString(R.string.make_aura_your_home), true, () -> {
                if (HomeRole.needsSetup(act)) {
                    HomeKeys.setTakeover(act, true);
                    if (!HomeKeys.set(act, true)) {
                        show(4, 1);
                        return;
                    }
                    finish();
                    host.homeHint(act.getString(R.string.home_now_opens_aura));
                    return;
                }
                finish();
                String m = HomeRole.make(act);
                if (m != null) host.homeHint(m);
            }), wrap(0));
            LinearLayout.LayoutParams sl = wrap(0);
            sl.leftMargin = Ui.dp(14);
            buttons.addView(button(act.getString(R.string.not_now), false, this::finish), sl);
            col.addView(buttons, wrap(40));
        }
        horizontal = true;
        return centred(col);
    }

    // ---- making Aura home where Android keeps Home for its own launcher ----------------------

    /** Steps done on the "On this TV" page; Aura running through setup; finished. */
    private final TextView[] marks = new TextView[3];
    private TextView setupStatus, setupButton;
    private boolean setupBusy, setupDone, lastDev, lastUsb;

    /** While a setup page is open, its ticks follow Android's own switches as they're flipped. */
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (page != 5 && page != 6) return;
            refreshSetup();
            postDelayed(this, 1200);
        }
    };

    private boolean devOn() {
        return Adb.devOptionsOn(act);
    }

    private boolean usbOn() {
        return android.provider.Settings.Global.getInt(act.getContentResolver(), android.provider.Settings.Global.ADB_ENABLED, 0) != 0;
    }

    /** Google TV keeps Home whatever is chosen: the ways Aura can take it over, once. */
    private View homeWays() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        col.addView(kicker(act.getString(R.string.one_more_step)), wrap(0));
        col.addView(title(act.getString(R.string.make_aura_your_home)), wrap(6));
        TextView body = line(act.getString(R.string.keeps_the_home_button_whatever, HomeRole.other(act)));
        body.setSingleLine(false);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setMaxWidth(Ui.dp(Ui.clampW(560)));
        body.setLineSpacing(Ui.dpf(3), 1f);
        col.addView(body, wrap(10));
        LinearLayout list = column(Gravity.START);
        way(list, act.getString(R.string.on_this_tv_recommended), () -> show(5, 1));
        way(list, act.getString(R.string.from_a_computer), () -> show(6, 1));
        if (HomeRole.byHand(act)) {
            way(list, act.getString(R.string.by_hand_in_accessibility), () -> {
                finish();
                String m = HomeRole.make(act);
                if (m != null) host.homeHint(m);
            });
        }
        way(list, act.getString(R.string.later), () -> {
            finish();
            host.homeHint(act.getString(R.string.whenever_you_like_settings_home));
        });
        col.addView(list, wrap(30));
        horizontal = false;
        return centred(col);
    }

    private void way(LinearLayout list, String label, Runnable run) {
        Row r = new Row(act, label);
        r.arrow();
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(Ui.clampW(400)), Ui.dp(42));
        l.topMargin = Ui.dp(list.getChildCount() == 0 ? 0 : 8);
        list.addView(r, l);
        r.setOnClickListener(v -> {
            int idx = targets.indexOf(r);
            if (idx >= 0) at = idx;
            run.run();
        });
        targets.add(r);
        actions.add(run);
    }

    /** The TV setting itself up, through USB debugging, the way a computer would: three steps that tick themselves off. */
    private View onTv() {
        LinearLayout col = column(Gravity.START);
        col.addView(kicker(act.getString(R.string.on_this_tv)), wrap(0));
        col.addView(title(act.getString(R.string.three_steps_once)), wrap(6));
        col.addView(line(act.getString(R.string.each_one_ticks_itself_off)), wrap(6));
        // Fire TV words it its own way: the device's name in About, and ADB debugging
        boolean fire = Trouble.fireTv(act);
        col.addView(stepRow(0, act.getString(R.string.turn_on_developer_options),
                act.getString(fire ? R.string.fire_about_press_name : R.string.settings_system_about_press_ok),
                button(act.getString(R.string.open_about), false, () -> openSettings(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS))), wrap(24));
        col.addView(stepRow(1, act.getString(fire ? R.string.turn_on_adb_debugging : R.string.turn_on_usb_debugging),
                act.getString(fire ? R.string.fire_switch_on_adb_debugging : R.string.in_developer_options_switch_on_2),
                button(act.getString(R.string.developer_options), false, () -> openSettings(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))), wrap(14));
        setupButton = button(setupDone ? act.getString(R.string.start_watching) : act.getString(R.string.connect), true, this::connect);
        col.addView(stepRow(2, act.getString(R.string.let_aura_in),
                act.getString(R.string.android_asks_allow_usb_debugging), setupButton), wrap(14));
        setupStatus = Ui.text(act, 14, Ui.medium, 0xE6FFFFFF);
        setupStatus.setSingleLine(false);
        setupStatus.setMaxWidth(Ui.dp(Ui.clampW(760)));
        col.addView(setupStatus, wrap(20));
        // some newer Google TVs have no plain USB debugging to connect through: wireless debugging, paired by code
        if (Adb.wireless()) col.addView(button(act.getString(R.string.no_usb_debugging_use_wireless), false, () -> show(7, 1)), wrap(12));
        lastDev = devOn();
        lastUsb = usbOn();
        refreshSetup();
        horizontal = false;
        return centred(col);
    }

    /** A step: its number (a tick once done), what to do, and the button that takes you there. */
    private View stepRow(int i, String head, String how, View action) {
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        TextView mark = Ui.text(act, 13, Ui.bold, 0xFFFFFFFF);
        mark.setGravity(Gravity.CENTER);
        mark.setText(String.valueOf(i + 1));
        mark.setBackground(pill(0x2EFFFFFF, 15));
        marks[i] = mark;
        r.addView(mark, new LinearLayout.LayoutParams(Ui.dp(30), Ui.dp(30)));
        LinearLayout words = column(Gravity.START);
        TextView h = Ui.text(act, 16, Ui.semibold, 0xFFFFFFFF);
        h.setText(head);
        words.addView(h);
        TextView s = Ui.text(act, 12.5f, Ui.regular, 0xA6FFFFFF);
        s.setSingleLine(false);
        s.setMaxLines(3);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        s.setText(how);
        words.addView(s, wrap(2));
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(Ui.dp(Ui.clampW(500)), ViewGroup.LayoutParams.WRAP_CONTENT);
        wl.leftMargin = Ui.dp(16);
        wl.rightMargin = Ui.dp(24);
        r.addView(words, wl);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(Ui.dp(206), ViewGroup.LayoutParams.WRAP_CONTENT);
        r.addView(action, al);
        return r;
    }

    private void mark(int i, boolean done) {
        if (marks[i] == null) return;
        marks[i].setText(done ? "✓" : String.valueOf(i + 1));
        marks[i].setTextColor(done ? 0xFF0B3D22 : 0xFFFFFFFF);
        marks[i].setBackground(pill(done ? 0xFF7BE0A8 : 0x2EFFFFFF, 15));
    }

    /** The first step still to do, for focus. */
    private int setupStart() {
        return setupDone ? 2 : !devOn() ? 0 : !usbOn() ? 1 : 2;
    }

    /** The ticks and the line under them, from Android's switches; focus moves on as a step is done. */
    private void refreshSetup() {
        boolean dev = devOn(), usb = usbOn();
        if (page == 5) {
            mark(0, dev || setupDone);
            mark(1, dev && usb || setupDone);
            mark(2, setupDone);
            if (!setupBusy && !setupDone) {
                setupStatus.setText(!dev ? act.getString(R.string.start_with_step_1) : !usb ? act.getString(R.string.developer_options_are_on_now) : act.getString(R.string.ready_press_connect));
            }
            // a step just done here: on to the next one's button
            if (dev && !lastDev && at == 0) focus(usb ? 2 : 1);
            else if (usb && !lastUsb && at <= 1) focus(2);
        } else if (page == 6 && !setupDone && Compat.granted(act, android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
            // the computer granted it: Aura can switch its Home button on by itself now
            HomeKeys.setTakeover(act, true);
            if (HomeKeys.set(act, true)) {
                setupDone = true;
                setupStatus.setText(act.getString(R.string.done_home_now_opens_aura));
                setupButton.setText(act.getString(R.string.start_watching));
                focus(targets.indexOf(setupButton));
            }
        }
        lastDev = dev;
        lastUsb = usb;
    }

    private void openSettings(String action) {
        HomeKeys.letTvHomePass();
        try {
            // Fire TV answers Android's settings links with a stand-in that bounces to Amazon's home
            act.startActivity(HomeActivity.fireSettings(act, new android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)));
        } catch (RuntimeException e) {
            try {
                act.startActivity(HomeActivity.fireSettings(act, new android.content.Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)));
            } catch (RuntimeException again) {
                // no settings app this one can open: the welcome stays where it is
            }
        }
    }

    /** Connect to the TV's own debugging, Android asking once; then every extra switched on, Home first. */
    private void connect() {
        if (setupDone) {
            finish();
            return;
        }
        if (setupBusy) return;
        if (!usbOn()) {
            setupStatus.setText(!devOn() ? act.getString(R.string.developer_options_first_step_1) : act.getString(R.string.switch_on_usb_debugging_first));
            return;
        }
        setupBusy = true;
        setupStatus.setText(act.getString(R.string.android_is_asking_on_the));
        new SafeThread(() -> {
            String r = Adb.connect(act);
            act.runOnUiThread(() -> {
                if (page != 5) {
                    setupBusy = false;
                    return;
                }
                if (r.equals(Adb.OK) || r.equals(Adb.OPEN_DOOR)) {
                    switchOn();
                    return;
                }
                setupBusy = false;
                setupStatus.setText(r.equals(Adb.DENIED) ? act.getString(R.string.android_didnt_let_aura_in_2)
                        : r.equals(Adb.OFF) ? act.getString(R.string.aura_cant_reach_debugging_yet)
                        : act.getString(R.string.couldnt_connect_try_again_in));
            });
        }, "welcome-connect", () -> {
            setupBusy = false;
            if (page == 5) setupStatus.setText(act.getString(R.string.couldnt_connect_try_again_in));
        }).start();
    }

    /** Setup's steps, counted on the line; Android restarts Aura at the very end, and the welcome comes back to say it's done. */
    private void switchOn() {
        Adb.runSetup(act, new Adb.Progress() {
            @Override
            public void step(int i, int n, String name) {
                String now = act.getString(R.string.switching_everything_on) + "  ·  " + act.getString(R.string.n_of_m, i + 1, n)
                        + (name.equals(act.getString(R.string.adb_speed)) ? "  ·  " + act.getString(R.string.about_a_minute) : "");
                if (setupStatus == null) return;
                act.runOnUiThread(() -> setupStatus.setText(now));
            }

            @Override
            public void restarting(int ok, int n, List<String> failed) {
                android.content.SharedPreferences.Editor ed = Prefs.device(act).edit().putBoolean("welcome_resume", true);
                if (!HomeRole.held(act)) {
                    HomeKeys.setTakeover(act, true);
                    ed.putBoolean("home_takeover", true).putBoolean("keys_wanted", true);
                }
                ed.commit();
            }

            @Override
            public void done(int ok, int n, List<String> failed) {
                act.runOnUiThread(() -> {
                    Prefs.device(act).edit().remove("welcome_resume").apply();
                    setupBusy = false;
                    finishSetup(failed);
                });
            }
        });
    }

    private void finishSetup(List<String> failed) {
        // granted now: should the service still be off, Aura switches it on itself
        if (!HomeRole.held(act)) {
            HomeKeys.setTakeover(act, true);
            HomeKeys.set(act, true);
        }
        setupDone = HomeRole.held(act) || HomeKeys.on(act);
        if (page == 7) {
            // back on the checklist, every step ticked, saying how it went
            show(5, -1);
            finishSetup(failed);
            return;
        }
        if (page != 5) return;
        setupStatus.setText(!setupDone ? act.getString(R.string.home_couldnt_be_handed_over)
                : failed == null || failed.isEmpty() ? act.getString(R.string.done_home_now_opens_aura_2)
                : act.getString(R.string.done_not_switched_on, android.text.TextUtils.join(", ", failed)));
        setupButton.setText(setupDone ? act.getString(R.string.start_watching) : act.getString(R.string.try_again));
        refreshSetup();
        focus(targets.indexOf(setupButton));
        // the TV's own home screen is still there, behind Aura (Android TV's, a maker's; never Google
        // TV's or Xiaomi's): once setup has gone through, asked once whether to switch it off
        if (setupDone && Adb.on(act) && Safety.tvHomeOn(act) && !retireAsked) {
            retireAsked = true;
            postDelayed(() -> {
                if (page == 5) show(9, 1);
            }, 1600);
        }
    }

    private boolean retireAsked, retireBusy;
    private TextView retireStatus;

    /**
     * Whether to switch the TV's own home screen off: with it on, it keeps memory busy behind Aura,
     * and on some TVs takes the Home button back. A plain yes or no, what each costs said first;
     * Settings, Set up on this TV undoes it.
     */
    private View retireAsk() {
        LinearLayout col = column(Gravity.CENTER_HORIZONTAL);
        String name = Safety.tvHomeName(act);
        col.addView(kicker(name.toUpperCase(java.util.Locale.getDefault())), wrap(0));
        col.addView(title(act.getString(R.string.switch_off_name_q, name)), wrap(6));
        TextView body = line(act.getString(R.string.retire_body_tv, name));
        body.setSingleLine(false);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setMaxWidth(Ui.dp(Ui.clampW(620)));
        body.setLineSpacing(Ui.dpf(3), 1f);
        col.addView(body, wrap(10));
        TextView undo = line(act.getString(R.string.nothing_is_deleted_settings_set));
        undo.setTextColor(0x80FFFFFF);
        col.addView(undo, wrap(12));
        LinearLayout buttons = new LinearLayout(act);
        buttons.addView(button(act.getString(R.string.yes_switch_it_off), true, this::retire), wrap(0));
        LinearLayout.LayoutParams nl = wrap(0);
        nl.leftMargin = Ui.dp(14);
        buttons.addView(button(act.getString(R.string.no_keep_it), false, () -> {
            if (!retireBusy) finish();
        }), nl);
        col.addView(buttons, wrap(34));
        retireStatus = Ui.text(act, 14, Ui.medium, 0xE6FFFFFF);
        retireStatus.setSingleLine(false);
        retireStatus.setGravity(Gravity.CENTER_HORIZONTAL);
        retireStatus.setMaxWidth(Ui.dp(Ui.clampW(620)));
        col.addView(retireStatus, wrap(18));
        horizontal = true;
        return centred(col);
    }

    private void retire() {
        if (retireBusy) return;
        retireBusy = true;
        retireStatus.setText(act.getString(R.string.switching_it_off));
        final Context app = act.getApplicationContext();
        new SafeThread(() -> {
            final String name = Safety.tvHomeName(app);
            Boolean took = Safety.retireTvHome(app, true);
            act.runOnUiThread(() -> {
                retireBusy = false;
                if (page != 9) return;
                if (took != null && took) {
                    finish();
                    host.homeHint(act.getString(R.string.tv_home_is_off, name));
                    return;
                }
                retireStatus.setText(took == null ? act.getString(R.string.aura_lost_the_connection_to)
                        : act.getString(R.string.android_didnt_allow_it_on));
            });
        }, "welcome-retire", () -> {
            retireBusy = false;
            if (page == 9) retireStatus.setText(act.getString(R.string.aura_lost_the_connection_to));
        }).start();
    }

    private Drop pairDrop;
    private boolean pairing;

    /**
     * Wireless debugging (Android 11+): the TV shows a pairing code in a dialog that closes as soon
     * as you leave it, so the code is typed on the phone, from a QR code, while the dialog stays open.
     */
    private View wireless() {
        FrameLayout f = new FrameLayout(act);
        LinearLayout row = new LinearLayout(act);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        pairDrop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onPairCode(String code) {
                pairWith(code);
            }
        });
        String url = pairDrop.only("/pair").start();
        Qr qr = url != null ? Qr.tryEncode(url + "/pair") : null;
        View code = qr != null ? new SettingsPanel.Code(act, qr) : new View(act);
        row.addView(code, new LinearLayout.LayoutParams(Ui.dp(200), Ui.dp(200)));
        LinearLayout col = column(Gravity.START);
        col.addView(kicker(act.getString(R.string.wireless_debugging_2)), wrap(0));
        col.addView(title(act.getString(R.string.pair_with_a_code)), wrap(6));
        String[] steps = {
                act.getString(R.string.developer_options_switch_on_wireless),
                act.getString(R.string.choose_pair_device_with_pairing),
                url != null ? act.getString(R.string.scan_this_with_your_phone) : act.getString(R.string.connect_the_tv_to_wi_2)};
        for (int i = 0; i < steps.length; i++) {
            TextView t = Ui.text(act, 15, Ui.medium, 0xE6FFFFFF);
            t.setSingleLine(false);
            t.setMaxWidth(Ui.dp(Ui.clampW(470)));
            t.setText((i + 1) + "   " + steps[i]);
            col.addView(t, wrap(i == 0 ? 18 : 10));
        }
        setupStatus = Ui.text(act, 14, Ui.medium, 0xB3FFFFFF);
        setupStatus.setSingleLine(false);
        setupStatus.setMaxWidth(Ui.dp(Ui.clampW(470)));
        setupStatus.setText(act.getString(R.string.waiting_for_the_code));
        col.addView(setupStatus, wrap(18));
        LinearLayout buttons = new LinearLayout(act);
        buttons.addView(button(act.getString(R.string.developer_options), true, () -> openSettings(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)), wrap(0));
        col.addView(buttons, wrap(18));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.leftMargin = Ui.dp(40);
        row.addView(col, cl);
        f.addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        horizontal = true;
        return f;
    }

    /** The code from the phone: paired in the background (the dialog is still open on the TV), then set up as on page one. */
    private void pairWith(String code) {
        if (pairing || page != 7) return;
        pairing = true;
        setupStatus.setText(act.getString(R.string.pairing_with_the_tv));
        new SafeThread(() -> {
            String r = Adb.pair(act, code);
            act.runOnUiThread(() -> {
                pairing = false;
                if (page != 7) return;
                if (r.equals(Adb.OK) || r.equals(Adb.OPEN_DOOR)) {
                    setupStatus.setText(act.getString(R.string.paired_switching_everything_on));
                    setupBusy = true;
                    switchOn();
                    return;
                }
                setupStatus.setText(r.equals(Adb.DENIED) ? act.getString(R.string.that_code_didnt_match_open)
                        : r.equals(Adb.OFF) ? act.getString(R.string.no_pairing_dialog_found_open_2)
                        : act.getString(R.string.pairing_didnt_finish_try_again));
            });
        }, "welcome-pair", () -> {
            pairing = false;
            if (page == 7) setupStatus.setText(act.getString(R.string.pairing_didnt_finish_try_again));
        }).start();
    }

    /** The same from a computer: the TV's address and two adb lines, and Aura finishes once the computer has run them. */
    private View fromPc() {
        LinearLayout col = column(Gravity.START);
        col.addView(kicker(act.getString(R.string.from_a_computer_2)), wrap(0));
        col.addView(title(act.getString(R.string.two_lines_on_a_computer)), wrap(6));
        TextView first = line(act.getString(R.string.on_the_tv_switch_on));
        first.setSingleLine(false);
        first.setMaxWidth(Ui.dp(Ui.clampW(760)));
        col.addView(first, wrap(10));
        String ip = Drop.address(act);
        TextView code = Ui.text(act, 15, android.graphics.Typeface.MONOSPACE, 0xFFFFFFFF);
        code.setSingleLine(false);
        code.setMaxWidth(Ui.dp(Ui.clampW(760)));
        String grant = android.os.Build.VERSION.SDK_INT >= 23
                ? "adb shell \"pm grant " + act.getPackageName()
                + " android.permission.WRITE_SECURE_SETTINGS; appops set " + act.getPackageName() + " WRITE_SETTINGS allow\""
                : "adb shell pm grant " + act.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
        code.setText("adb connect " + (ip != null ? ip : "<" + act.getString(R.string.the_tvs_ip) + ">") + ":5555\n" + grant);
        code.setLineSpacing(Ui.dpf(6), 1f);
        code.setBackground(pill(0x33000000, 14));
        code.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(14));
        col.addView(code, wrap(14));
        TextView then = line(act.getString(R.string.allow_the_question_the_tv));
        then.setSingleLine(false);
        then.setMaxWidth(Ui.dp(Ui.clampW(760)));
        col.addView(then, wrap(14));
        setupStatus = Ui.text(act, 14, Ui.medium, 0xE6FFFFFF);
        setupStatus.setText(setupDone ? act.getString(R.string.done_home_now_opens_aura) : act.getString(R.string.waiting_for_the_computer));
        col.addView(setupStatus, wrap(18));
        LinearLayout buttons = new LinearLayout(act);
        buttons.addView(button(devOn() ? act.getString(R.string.developer_options) : act.getString(R.string.open_about), false, () -> openSettings(devOn()
                ? android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS : android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS)), wrap(0));
        setupButton = button(setupDone ? act.getString(R.string.start_watching) : act.getString(R.string.later), true, () -> {
            finish();
            if (!setupDone) host.homeHint(act.getString(R.string.whenever_you_like_settings_home));
        });
        LinearLayout.LayoutParams sl = wrap(0);
        sl.leftMargin = Ui.dp(14);
        buttons.addView(setupButton, sl);
        col.addView(buttons, wrap(22));
        horizontal = true;
        return centred(col);
    }

    // ---- pieces ------------------------------------------------------------------------------

    private View tip(String keys, String what) {
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView chip = Ui.caps(act, 7.5f, 0xFFFFFFFF, 0.24f);
        chip.setShadowLayer(0, 0, 0, 0);
        chip.setText(keys);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(pill(0x2EFFFFFF, 8));
        chip.setPadding(Ui.dp(10), Ui.dp(6), Ui.dp(10), Ui.dp(6));
        chip.setMinWidth(Ui.dp(92));
        r.addView(chip, wrap(0));
        TextView t = Ui.text(act, 15, Ui.medium, 0xE6FFFFFF);
        t.setText(what);
        LinearLayout.LayoutParams tl = wrap(0);
        tl.leftMargin = Ui.dp(16);
        r.addView(t, tl);
        return r;
    }

    private TextView button(String text, boolean primary, Runnable run) {
        TextView b = Ui.text(act, 15, Ui.semibold, 0xFFFFFFFF);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(26), Ui.dp(12), Ui.dp(26), Ui.dp(12));
        b.setFocusable(true);
        GradientDrawable idle = pill(primary ? 0x40FFFFFF : 0x1FFFFFFF, 24), lit = pill(0xFFFFFFFF, 24);
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(has ? lit : idle);
            b.setTextColor(has ? 0xFF111111 : 0xFFFFFFFF);
            float sc = has ? (Ui.reduceMotion ? 1f : 1.06f) : 1f;
            b.animate().scaleX(sc).scaleY(sc).setDuration(Ui.calm() ? Ui.LOW_FOCUS_IN : 260).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
        });
        b.setOnClickListener(v -> {
            int idx = targets.indexOf(b);
            if (idx >= 0) at = idx;
            run.run();
        });
        targets.add(b);
        actions.add(run);
        return b;
    }

    private TextView kicker(String s) {
        TextView t = Ui.caps(act, 8, 0x99FFFFFF, 0.4f);
        t.setText(s);
        return t;
    }

    private TextView title(String s) {
        TextView t = Ui.text(act, 44, Ui.heavy, 0xFFFFFFFF);
        t.setIncludeFontPadding(true);
        t.setLetterSpacing(-0.04f);
        t.setText(s);
        return t;
    }

    private TextView line(String s) {
        TextView t = Ui.text(act, 15, Ui.regular, 0xB3FFFFFF);
        t.setText(s);
        return t;
    }

    private LinearLayout column(int gravity) {
        LinearLayout l = new LinearLayout(act);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(gravity);
        l.setClipChildren(false);
        l.setClipToPadding(false);
        return l;
    }

    private View centred(View v) {
        FrameLayout f = new FrameLayout(act);
        f.setClipChildren(false);
        f.addView(v, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return f;
    }

    private static LinearLayout.LayoutParams wrap(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(top);
        return p;
    }

    private static LinearLayout.LayoutParams rowLp() {
        int w = Ui.isCompact() ? Math.min(330, Math.max(220, (Ui.clampW(640) - 36) / 2)) : Ui.clampW(330);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(w), Ui.dp(38));
        p.topMargin = Ui.dp(5);
        return p;
    }

    private static GradientDrawable pill(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Ui.dpf(radiusDp));
        return g;
    }

    /**
     * A home screen in miniature: a dusk photograph, and over it either Aura's sidebar, widgets and
     * apps, or tvOS's apps alone on a frosted dock, the shows of the lit app above them. Lifts and
     * takes a white ring when focused.
     */
    private static final class StyleCard extends View {
        private final boolean tvos;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path hill = new Path();
        private Shader sky, glow;
        private float lit;
        private ValueAnimator ringAnim;

        StyleCard(Context c, boolean tvos) {
            super(c);
            this.tvos = tvos;
            setFocusable(true);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Ui.dpf(2.5f));
            ring.setColor(0xFFFFFFFF);
            setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(16));
                }
            });
            setClipToOutline(true);
            setOnFocusChangeListener((v, has) -> {
                boolean calm = Ui.calm();
                float sc = has ? (Ui.reduceMotion ? 1.03f : 1.07f) : 1f;
                animate().scaleX(sc).scaleY(sc).translationZ(has && !calm ? Ui.dpf(14) : 0f)
                        .setDuration(calm ? Ui.LOW_FOCUS_IN : 320).setStartDelay(0)
                        .setInterpolator(has && !calm ? Ui.SPRING : Ui.EASE_DECEL).start();
                if (ringAnim != null) ringAnim.cancel();
                if (calm) {
                    lit = has ? 1f : 0f;
                    invalidate();
                    return;
                }
                ringAnim = ValueAnimator.ofFloat(lit, has ? 1f : 0f);
                ringAnim.setDuration(240);
                ringAnim.addUpdateListener(x -> {
                    lit = (float) x.getAnimatedValue();
                    invalidate();
                });
                ringAnim.start();
            });
        }

        @Override
        protected void onDetachedFromWindow() {
            if (ringAnim != null) {
                ringAnim.cancel();
                ringAnim = null;
            }
            animate().cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            sky = new LinearGradient(0, 0, 0, h, new int[]{0xFF27305E, 0xFF7D5A8C, 0xFFF0A27A}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            glow = new RadialGradient(w * 0.68f, h * 0.7f, w * 0.35f, 0x66FFD9A0, 0x00FFD9A0, Shader.TileMode.CLAMP);
            hill.reset();
            hill.moveTo(0, h * 0.78f);
            hill.cubicTo(w * 0.25f, h * 0.66f, w * 0.45f, h * 0.84f, w * 0.7f, h * 0.72f);
            hill.cubicTo(w * 0.85f, h * 0.66f, w * 0.95f, h * 0.7f, w, h * 0.68f);
            hill.lineTo(w, h);
            hill.lineTo(0, h);
            hill.close();
        }

        private void box(Canvas c, float l, float t, float rt, float b, float rad, int color) {
            p.setShader(null);
            p.setColor(color);
            r.set(l, t, rt, b);
            c.drawRoundRect(r, rad, rad, p);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), u = w / 304f;
            if (w == 0) return;
            // opaque again: the last shape drawn may have left the paint translucent
            p.setColor(0xFFFFFFFF);
            p.setShader(sky);
            c.drawRect(0, 0, w, h, p);
            p.setShader(glow);
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            p.setColor(0xFF2B2240);
            c.drawPath(hill, p);
            int[] apps = {0xFFE50914, 0xFF1E88E5, 0xFF0F9D58, 0xFFF4B400, 0xFF7E57C2, 0xFF26A69A};
            if (tvos) {
                // the clock and Control Center, top right
                box(c, w - 70 * u, 10 * u, w - 34 * u, 22 * u, 6 * u, 0x40FFFFFF);
                box(c, w - 29 * u, 10 * u, w - 17 * u, 22 * u, 6 * u, 0x40FFFFFF);
                // the lit app's shows, above the dock
                float sw = 56 * u, sg = 7 * u, top = h - 98 * u;
                for (int i = 0; i < 4; i++) {
                    float l = 22 * u + i * (sw + sg);
                    box(c, l, top, l + sw, top + 32 * u, 5 * u, i == 0 ? 0xD9FFFFFF : 0x59FFFFFF);
                }
                // the frosted dock, edge to edge, and the apps on it
                box(c, -4 * u, h - 56 * u, w + 4 * u, h - 14 * u, 0, 0x33FFFFFF);
                float tw = 40 * u, tg = 7 * u;
                for (int i = 0; i < 6; i++) {
                    float l = 22 * u + i * (tw + tg);
                    box(c, l, h - 48 * u, l + tw, h - 25 * u, 4 * u, i == 0 ? apps[0] : Ui.alpha(apps[i], 0.85f));
                }
                ring(c, 22 * u, h - 48 * u, 22 * u + tw, h - 25 * u, 4 * u);
                // the next row, just showing at the foot
                for (int i = 0; i < 6; i++) {
                    float l = 22 * u + i * (tw + tg);
                    box(c, l, h - 8 * u, l + tw, h + 16 * u, 4 * u, 0x40FFFFFF);
                }
            } else {
                // the sidebar: 4 icons (2 + hairline divider + 2)
                float cy = h * 0.5f;
                box(c, 9 * u, cy - 38 * u, 22 * u, cy + 38 * u, 6.5f * u, 0x40FFFFFF);
                box(c, 13 * u, cy - 29 * u, 18 * u, cy - 24 * u, 2.5f * u, 0xB3FFFFFF);
                box(c, 13 * u, cy - 14 * u, 18 * u, cy - 9 * u, 2.5f * u, 0xB3FFFFFF);
                box(c, 12 * u, cy - 0.5f * u, 19 * u, cy + 0.5f * u, 0.5f * u, 0x55FFFFFF);
                box(c, 13 * u, cy + 9 * u, 18 * u, cy + 14 * u, 2.5f * u, 0xB3FFFFFF);
                box(c, 13 * u, cy + 24 * u, 18 * u, cy + 29 * u, 2.5f * u, 0xB3FFFFFF);
                // the greeting and the clock
                box(c, 34 * u, 12 * u, 92 * u, 19 * u, 3 * u, 0xCCFFFFFF);
                box(c, 34 * u, 23 * u, 70 * u, 27 * u, 2 * u, 0x80FFFFFF);
                box(c, w - 52 * u, 11 * u, w - 12 * u, 23 * u, 6 * u, 0x40FFFFFF);
                // calm 2-card editorial widgets: wide Smart Stack hero + Quick Hub companion
                float[] ww = {152, 93};
                float x = 34 * u;
                for (int i = 0; i < 2; i++) {
                    box(c, x, 38 * u, x + ww[i] * u, 82 * u, 7 * u, i == 0 ? 0x44FFFFFF : 0x34FFFFFF);
                    box(c, x + 8 * u, 46 * u, x + 8 * u + ww[i] * 0.36f * u, 50 * u, 2 * u, i == 0 ? 0xB3FFD58A : 0x99FFFFFF);
                    box(c, x + 8 * u, 56 * u, x + 8 * u + ww[i] * 0.62f * u, 63 * u, 2 * u, 0xE6FFFFFF);
                    if (i == 0) {
                        box(c, x + 8 * u, 69 * u, x + 8 * u + ww[0] * 0.45f * u, 72.5f * u, 1.8f * u, 0x66FFFFFF);
                    } else {
                        box(c, x + 8 * u, 68 * u, x + 36 * u, 76 * u, 4 * u, 0x38FFFFFF);
                        box(c, x + 40 * u, 68 * u, x + 68 * u, 76 * u, 4 * u, 0x29FFFFFF);
                    }
                    x += (ww[i] + 7) * u;
                }
                // the apps, two rows
                float tw = 37 * u, tg = 6 * u;
                for (int row = 0; row < 2; row++) {
                    for (int i = 0; i < 6; i++) {
                        float l = 34 * u + i * (tw + tg), t = 96 * u + row * 34 * u;
                        box(c, l, t, l + tw, t + 23 * u, 4 * u, row == 0 ? Ui.alpha(apps[i], 0.9f) : 0x40FFFFFF);
                    }
                }
                ring(c, 34 * u, 96 * u, 34 * u + tw, 119 * u, 4 * u);
            }
            if (lit > 0f) {
                ring.setAlpha(Math.round(255 * lit));
                float in = ring.getStrokeWidth() / 2f;
                r.set(in, in, w - in, h - in);
                c.drawRoundRect(r, Ui.dpf(16) - in, Ui.dpf(16) - in, ring);
            }
        }

        /** The focused app's thin white ring, in miniature. */
        private void ring(Canvas c, float l, float t, float rt, float b, float rad) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dpf(1.2f));
            p.setColor(0xFFFFFFFF);
            r.set(l - Ui.dpf(1.5f), t - Ui.dpf(1.5f), rt + Ui.dpf(1.5f), b + Ui.dpf(1.5f));
            c.drawRoundRect(r, rad + Ui.dpf(1.5f), rad + Ui.dpf(1.5f), p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    /** A feature's row: its name, and a switch that slides; white when focused, like Settings. */
    private static final class Row extends FrameLayout {
        private final TextView label;
        private final View track, knob;
        private final GradientDrawable idle = pill(0x1AFFFFFF, 19), lit = pill(0xFFFFFFFF, 19);
        private boolean on, chevron;

        Row(Context c, String text) {
            super(c);
            setFocusable(true);
            setBackground(idle);
            label = Ui.text(c, 15, Ui.semibold, 0xFFFFFFFF);
            label.setText(text);
            // the row's width less the switch beside it
            int rowW = Ui.isCompact() ? Math.min(330, Math.max(220, (Ui.clampW(640) - 36) / 2)) : Ui.clampW(330);
            label.setMaxWidth(Ui.dp(Math.max(140, rowW - 72)));
            Ui.shrinkToWidth(label, 12f);
            LayoutParams ll = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
            ll.leftMargin = Ui.dp(18);
            addView(label, ll);
            track = new View(c);
            LayoutParams tl = new LayoutParams(Ui.dp(34), Ui.dp(20), Gravity.END | Gravity.CENTER_VERTICAL);
            tl.rightMargin = Ui.dp(14);
            addView(track, tl);
            knob = new View(c);
            knob.setBackground(pill(0xFFFFFFFF, 8));
            knob.setElevation(Ui.dpf(1));
            LayoutParams kl = new LayoutParams(Ui.dp(16), Ui.dp(16), Gravity.END | Gravity.CENTER_VERTICAL);
            kl.rightMargin = Ui.dp(16);
            addView(knob, kl);
            setOnFocusChangeListener((v, has) -> paint(has));
        }

        void arrow() {
            chevron = true;
            removeView(knob);
            ((LayoutParams) track.getLayoutParams()).width = Ui.dp(9);
            ((LayoutParams) track.getLayoutParams()).height = Ui.dp(14);
            paint(false);
        }

        void set(boolean v) {
            on = v;
            knob.animate().translationX(on ? 0 : -Ui.dp(14)).setDuration(220).setStartDelay(0).setInterpolator(Ui.EMPHASIZED).start();
            paint(hasFocus());
        }

        private void paint(boolean focused) {
            setBackground(focused ? lit : idle);
            label.setTextColor(focused ? 0xFF111111 : 0xFFFFFFFF);
            if (chevron) {
                android.graphics.drawable.Drawable d = getContext().getDrawable(R.drawable.ic_chevron).mutate();
                d.setTint(focused ? 0xFF111111 : 0xFFFFFFFF);
                track.setBackground(d);
                return;
            }
            // green when on; off, a grey that reads on the white focused row and on the glass alike
            track.setBackground(pill(on ? 0xFF34C759 : focused ? 0x33000000 : 0x40FFFFFF, 10));
        }
    }

    /**
     * A small moving picture of each feature, drawn rather than loaded: shapes and gradients, so it
     * costs nothing to keep. It moves once each time its row is reached or switched, then rests.
     */
    private static final class Preview extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path path = new Path();
        private final Random rnd = new Random(7);
        private final float[] stars = new float[60];
        private final android.graphics.Camera cam = new android.graphics.Camera();
        private final android.graphics.Matrix matrix = new android.graphics.Matrix();
        private final android.graphics.Matrix sm = new android.graphics.Matrix();
        /** Gradients are made once and moved with a matrix: a fresh large one each frame costs this GPU ~15 ms. */
        private final java.util.HashMap<String, Shader> shaders = new java.util.HashMap<>();
        private final float[] cities = new float[120];
        private String kind = "", weatherText = "";
        private float t;
        private ValueAnimator anim;

        Preview(Context c) {
            super(c);
            for (int i = 0; i < stars.length; i++) stars[i] = rnd.nextFloat();
            for (int i = 0; i < cities.length; i++) cities[i] = rnd.nextFloat();
        }

        private Shader linear(int c1, int c2, boolean vertical) {
            String k = "l" + c1 + ":" + c2 + vertical;
            Shader g = shaders.get(k);
            if (g == null) shaders.put(k, g = new LinearGradient(0, 0, vertical ? 0 : 1, 1, c1, c2, Shader.TileMode.CLAMP));
            return g;
        }

        private Shader glow(int color) {
            String k = "r" + color;
            Shader g = shaders.get(k);
            if (g == null) shaders.put(k, g = new RadialGradient(0, 0, 1, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
            return g;
        }

        /** {@code g} stretched over the box, at {@code alpha}. */
        private void paint(Canvas c, Shader g, float l, float tp, float rt, float b, float rad, int alpha) {
            sm.setScale(Math.max(1, rt - l), Math.max(1, b - tp));
            sm.postTranslate(l, tp);
            g.setLocalMatrix(sm);
            p.setShader(g);
            p.setColor(0xFF000000);
            p.setAlpha(alpha);
            r.set(l, tp, rt, b);
            if (rad > 0) c.drawRoundRect(r, rad, rad, p);
            else c.drawRect(r, p);
            p.setShader(null);
            p.setAlpha(255);
        }

        private void spot(Canvas c, int color, float cx, float cy, float radius) {
            Shader g = glow(color);
            sm.setScale(radius, radius);
            sm.postTranslate(cx, cy);
            g.setLocalMatrix(sm);
            p.setShader(g);
            c.drawCircle(cx, cy, radius, p);
            p.setShader(null);
        }

        void show(String k) {
            if (!k.equals(kind)) {
                kind = k;
                fresh(k);
                setAlpha(0f);
                animate().alpha(1f).setDuration(320).setStartDelay(0).setInterpolator(Ui.SOFT).start();
            }
            // one easing pass, then still: under the full-screen frost every frame costs this GPU ~18 ms
            if (anim == null) {
                anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(3600);
                anim.setInterpolator(Ui.SOFT);
                anim.addUpdateListener(a -> {
                    t = (float) a.getAnimatedValue();
                    invalidate();
                });
            }
            anim.cancel();
            anim.start();
        }

        private void fresh(String k) {
            if (k.equals("weather")) {
                Weather.Now now = Weather.now(getContext());
                weatherText = (now != null ? now.temp : 24) + "\u00B0   "
                        + android.text.format.DateFormat.getTimeFormat(getContext()).format(new java.util.Date());
            }
        }

        void stop() {
            if (anim != null) anim.cancel();
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w == 0) return;
            boolean on = true;
            switch (kind) {
                case "shelf":
                    shelf(c, w, h);
                    break;
                case "parallax":
                    parallax(c, w, h);
                    break;
                case "stack":
                    stack(c, w, h);
                    break;
                case "weather":
                    weather(c, w, h);
                    break;
                case "daily":
                    daily(c, w, h);
                    break;
                case "picks":
                    picks(c, w, h);
                    break;
                case "flyovers":
                    flyovers(c, w, h);
                    break;
                default:
                    on = false;
            }
            if (!on) c.drawColor(0);
        }

        private float dp(float v) {
            return Ui.dpf(v);
        }

        private void round(Canvas c, float l, float tp, float rt, float b, float rad, int color) {
            p.setShader(null);
            p.setColor(color);
            r.set(l, tp, rt, b);
            c.drawRoundRect(r, rad, rad, p);
        }

        private void grad(Canvas c, float l, float tp, float rt, float b, float rad, int c1, int c2) {
            paint(c, linear(c1, c2, false), l, tp, rt, b, rad, 255);
        }

        /** Shows above a row of tiles, the first tile lit; the shelf breathes in and out. */
        private void shelf(Canvas c, float w, float h) {
            float pad = dp(16), gap = dp(8), cw = (w - pad * 2 - gap * 2) / 3f;
            float rise = (float) Math.sin(t * Math.PI * 2) * dp(2);
            int[][] posters = {{0xFF6A3093, 0xFFA044FF}, {0xFFE65C00, 0xFFF9D423}, {0xFF1D976C, 0xFF93F9B9}};
            for (int i = 0; i < 3; i++) {
                float l = pad + i * (cw + gap);
                grad(c, l, pad + rise, l + cw, pad + cw * 0.88f + rise, dp(8), posters[i][0], posters[i][1]);
                round(c, l + dp(8), pad + cw * 0.88f - dp(14) + rise, l + cw * 0.6f, pad + cw * 0.88f - dp(10) + rise, dp(2), 0xE6FFFFFF);
            }
            float tw = (w - pad * 2 - gap * 3) / 4f, top = h - pad - tw * 0.56f;
            int[] tiles = {0xFFE50914, 0xFF1E88E5, 0xFF7E57C2, 0xFF26A69A};
            for (int i = 0; i < 4; i++) {
                float l = pad + i * (tw + gap);
                round(c, l, top, l + tw, top + tw * 0.56f, dp(7), Ui.alpha(tiles[i], i == 0 ? 1f : 0.55f));
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(2));
            round(c, pad - dp(2), top - dp(2), pad + tw + dp(2), top + tw * 0.56f + dp(2), dp(9), 0xFFFFFFFF);
            p.setStyle(Paint.Style.FILL);
        }

        /** One tile turning toward you, its light sliding across. */
        private void parallax(Canvas c, float w, float h) {
            float a = (float) Math.sin(t * Math.PI * 2);
            float tw = w * 0.5f, th = tw * 0.56f, cx = w / 2f, cy = h / 2f;
            c.save();
            android.graphics.Matrix m = matrix;
            cam.save();
            cam.rotateY(a * 12f);
            cam.rotateX(-a * 4f);
            cam.getMatrix(m);
            cam.restore();
            m.preTranslate(-cx, -cy);
            m.postTranslate(cx, cy);
            c.concat(m);
            grad(c, cx - tw / 2, cy - th / 2, cx + tw / 2, cy + th / 2, dp(12), 0xFF2B5876, 0xFF4E4376);
            // the art floats a layer above the glass and moves a little more
            c.translate(a * dp(6), 0);
            p.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, th * 0.22f, p);
            c.translate(-a * dp(6), 0);
            c.save();
            r.set(cx - tw / 2, cy - th / 2, cx + tw / 2, cy + th / 2);
            path.reset();
            path.addRoundRect(r, dp(12), dp(12), Path.Direction.CW);
            c.clipPath(path);
            spot(c, 0x55FFFFFF, cx + a * tw * 0.4f, cy - th * 0.3f, tw * 0.6f);
            c.restore();
            c.restore();
        }

        /** Three cards stacked; the front one slides away to show the next. */
        private void stack(Canvas c, float w, float h) {
            float cw = w * 0.62f, ch = h * 0.56f, cx = w / 2f, cy = h / 2f + dp(6);
            int[][] cards = {{0xFF0F2027, 0xFF2C5364}, {0xFF8E2DE2, 0xFF4A00E0}, {0xFFF7971E, 0xFFFFD200}};
            float slide = Math.max(0f, (t % 0.5f) * 2f - 0.6f) / 0.4f;
            int front = (int) (t * 2) % 3;
            for (int k = 2; k >= 0; k--) {
                int i = (front + k) % 3;
                float off = k * dp(8) - (k == 0 ? 0 : slide * dp(8));
                float y = cy - off - (k == 0 ? slide * ch * 1.2f : 0);
                float shrink = k * dp(10);
                paint(c, linear(cards[i][0], cards[i][1], false), cx - cw / 2 + shrink, y - ch / 2, cx + cw / 2 - shrink, y + ch / 2,
                        dp(12), k == 0 ? (int) (255 * (1f - slide)) : 255);
            }
            for (int i = 0; i < 3; i++) round(c, w - dp(18), cy - dp(10) + i * dp(9), w - dp(14), cy - dp(5) + i * dp(9), dp(2),
                    i == front ? 0xFFFFFFFF : 0x66FFFFFF);
        }

        /** The corner pill with tonight's temperature, and a sun that rises and sets behind it. */
        private void weather(Canvas c, float w, float h) {
            paint(c, linear(0xFF1C3B6E, 0xFF5B86C4, true), 0, 0, w, h, 0, 255);
            float sx = w * (0.2f + 0.45f * t), sy = h * 0.9f - (float) Math.sin(t * Math.PI / 2) * h * 0.55f;
            spot(c, 0xFFFFE08A, sx, sy, dp(40));
            round(c, w - dp(150), dp(16), w - dp(16), dp(46), dp(15), 0x40FFFFFF);
            p.setColor(0xFFFFFFFF);
            p.setTypeface(Ui.semibold);
            p.setTextSize(dp(14));
            c.drawText(weatherText, w - dp(136), dp(36), p);
        }

        /** Hills under a morning sky, the photograph's caption beneath. */
        private void daily(Canvas c, float w, float h) {
            paint(c, linear(0xFFFFB88C, 0xFFDE6262, true), 0, 0, w, h, 0, 255);
            float drift = t * dp(30);
            hills(c, w, h, h * 0.55f, 0xFF7B3F61, drift * 0.5f);
            hills(c, w, h, h * 0.7f, 0xFF3E2047, drift);
            round(c, dp(18), h - dp(30), dp(150), h - dp(24), dp(3), 0xE6FFFFFF);
            round(c, dp(18), h - dp(20), dp(100), h - dp(16), dp(2), 0x99FFFFFF);
        }

        private void hills(Canvas c, float w, float h, float base, int color, float shift) {
            path.reset();
            path.moveTo(0, h);
            for (float x = 0; ; x = Math.min(w, x + dp(8))) {
                path.lineTo(x, base - (float) (Math.sin((x + shift) / dp(60)) * dp(14) + Math.sin((x + shift) / dp(23)) * dp(5)));
                if (x >= w) break;
            }
            path.lineTo(w, h);
            path.close();
            p.setColor(color);
            c.drawPath(path, p);
        }

        /** A poster with a slow sheen, rated and ready. */
        private void picks(Canvas c, float w, float h) {
            float ph = h - dp(32), pw = ph * 0.68f, l = dp(24), tp = dp(16);
            grad(c, l, tp, l + pw, tp + ph, dp(10), 0xFF41295A, 0xFF2F0743);
            float sx = l + (t * 2f - 0.5f) * pw;
            c.save();
            r.set(l, tp, l + pw, tp + ph);
            path.reset();
            path.addRoundRect(r, dp(10), dp(10), Path.Direction.CW);
            c.clipPath(path);
            paint(c, linear(0x00FFFFFF, 0x33FFFFFF, false), sx - dp(30), tp, sx, tp + ph, 0, 255);
            paint(c, linear(0x33FFFFFF, 0x00FFFFFF, false), sx, tp, sx + dp(30), tp + ph, 0, 255);
            c.restore();
            float x = l + pw + dp(20);
            round(c, x, tp + dp(30), x + dp(140), tp + dp(44), dp(4), 0xFFFFFFFF);
            round(c, x, tp + dp(54), x + dp(90), tp + dp(62), dp(3), 0x99FFFFFF);
            p.setColor(0xFFFFC857);
            p.setTypeface(Ui.semibold);
            p.setTextSize(dp(13));
            c.drawText("★ 8.2", x, tp + dp(86), p);
        }

        /** Earth's night side turning under the station: a lit rim, cities and stars. */
        private void flyovers(Canvas c, float w, float h) {
            c.drawColor(0xFF02040A);
            p.setColor(0xFFFFFFFF);
            for (int i = 0; i < stars.length; i += 2) {
                p.setAlpha((int) (80 + 120 * stars[i + 1]));
                c.drawCircle(stars[i] * w, stars[i + 1] * h * 0.5f, dp(0.8f), p);
            }
            p.setAlpha(255);
            float rad = w * 1.4f, cx = w / 2f, cy = h + rad - h * 0.38f;
            String key = "earth" + (int) w;
            Shader limb = shaders.get(key);
            if (limb == null) {
                shaders.put(key, limb = new RadialGradient(cx, cy, rad + dp(14), new int[]{0xFF0B1426, 0xFF0B1426, 0xFF3A7BD5, 0x003A7BD5},
                        new float[]{0f, (rad - dp(4)) / (rad + dp(14)), rad / (rad + dp(14)), 1f}, Shader.TileMode.CLAMP));
            }
            p.setShader(limb);
            c.drawCircle(cx, cy, rad + dp(14), p);
            p.setShader(null);
            p.setColor(0xFFFFC46B);
            for (int i = 0; i < cities.length; i += 3) {
                float x = (cities[i] * 1.6f - 0.3f + t * 0.3f) % 1.3f * w;
                float y = h * 0.66f + cities[i + 1] * h * 0.32f;
                p.setAlpha((int) (120 + cities[i + 2] * 135));
                c.drawCircle(x, y, dp(0.6f + cities[i + 2]), p);
            }
            p.setAlpha(255);
        }
    }
}

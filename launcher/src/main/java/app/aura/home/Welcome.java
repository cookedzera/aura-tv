package app.aura.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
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

/**
 * The first time Aura opens on a TV, and only then: somebody left the lights on ({@link WelcomeLake}).
 * A greeting; then the layout and the look of the apps, each tried on this TV's own apps at their real
 * size in the lower half of the same scene ({@link WelcomeHome}); then whether Home should open Aura.
 * "Keep defaults" goes straight to the last. Everything else waits in Settings. Where Android keeps
 * Home for its own launcher (Google TV, Fire TV), the setup pages hand it to Aura, on the TV itself
 * through USB debugging or from a phone or computer. Built only when shown, and let go of when done.
 */
final class Welcome extends FrameLayout {
    interface Host {
        /** Up to {@code n} installed apps, for showing the looks with real art. */
        List<AppRepo.App> sample(int n);

        void applied(String what);

        void done();

        /** It's about to fade: what's behind shows again. */
        default void leaving() {
        }

        /** What happened when asked to make Aura home, or what to do next. */
        void homeHint(String text);
    }

    private final Activity act;
    private final Backdrop backdrop;
    private final Host host;
    private final FrameLayout stage;
    private final WelcomeLake lake;
    /** The home screen being chosen, and where you go back; they stay as the pages change. */
    private final WelcomeHome home;
    private final TextView back;
    private boolean onBack;
    private View pageView;
    private int page = -1;
    // the page's focusable things, moved through by hand
    private final List<View> targets = new ArrayList<>();
    private final List<Runnable> actions = new ArrayList<>();
    private int at;
    private boolean horizontal;
    /** On a page with a choice: takes the one at this place, and nothing past the last of them. */
    private Pick choosing;
    private static final int INK = 0xFFFBFDFF, SOFT = 0xE6E3EDF9, NIGHT = 0xFF071528;
    private static final int GREEN = 0xFF8FE3A6, GREEN_WASH = 0x267BE0A8;
    /** The looks to choose from, as the design has them; Apple TV's comes with its layout and is in Settings. */
    private static final String[] STYLES = {"glass", "aurora", "original"};
    /** What's being chosen, what there was before, and "Keep defaults". */
    private String layout = "aura", style = "glass", layoutWas = "aura", styleWas;
    private boolean quick;
    /** Opened after an update, for what's new: it ends back on Home, and nothing is set up again. */
    private boolean news;
    private String late;
    /** Where Back leads from "Make Aura your home"; -1 when it was opened there. */
    private int beforeHome = -1;
    private LinearLayout permRow;
    private TextView adbStateChip;

    Welcome(Activity a, Backdrop b, Host h) {
        super(a);
        act = a;
        backdrop = b;
        host = h;
        home = new WelcomeHome(a);
        lake = new WelcomeLake(a, (photo, soft) -> {
            List<String> looks = new ArrayList<>(java.util.Arrays.asList(STYLES));
            if (!looks.contains(shownStyle())) looks.add(shownStyle());
            looks.remove(shownStyle());
            looks.add(0, shownStyle());
            home.paint(photo, soft, host.sample(5), looks, news);
        });
        addView(lake, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Plane set = new Plane(a);
        set.put(home, 0, 0, W, H);
        Horizon.Mark mark = new Horizon.Mark(a);
        mark.warm();
        set.put(mark, 67.8f, 43.6f, 30, 30);
        TextView name = Ui.text(a, 23.4f, Ui.semibold, INK);
        name.setLetterSpacing(-.036f);
        name.setText(R.string.app_name);
        set.box(name, 103, 40, 200, 38, Gravity.START | Gravity.CENTER_VERTICAL);
        addView(set, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        back = Ui.text(a, 14.6f, Ui.medium, INK);
        back.setText(R.string.welcome_back);
        back.setGravity(Gravity.CENTER);
        back.setPadding(Ui.dp(10), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        back.setCompoundDrawablePadding(Ui.dp(5));
        back.setCompoundDrawables(glyph(R.drawable.ic_go_back, 18, INK), null, null, null);
        back.setFocusable(true);
        back.setAlpha(0f);
        back.setVisibility(INVISIBLE);
        back.setOnFocusChangeListener((v, has) -> back.setBackground(has ? pill(0x29FFFFFF, 18) : null));
        back.setOnClickListener(v -> key(KeyEvent.KEYCODE_BACK));
        set.box(back, 741, 40, 162, 38, Gravity.END | Gravity.CENTER_VERTICAL);
        stage = new FrameLayout(a);
        stage.setClipChildren(false);
        addView(stage, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Only on a fresh install, never after an update: the first install and the last one are the same moment. */
    static boolean due(Context c) {
        if (Prefs.device(c).getBoolean("welcomed", false)) return false;
        if (Updater.justInstalled(c)) return true;
        Prefs.device(c).edit().putBoolean("welcomed", true).apply();
        return false;
    }

    /** Android restarted Aura in the middle of setup (a permission can do that): back to where it was. */
    static boolean resuming(Context c) {
        return Prefs.device(c).getBoolean("welcome_resume", false) || onPc(c);
    }

    private static final long PC_MS = 15 * 60_000;

    private static boolean onPc(Context c) {
        long gone = System.currentTimeMillis() - Prefs.device(c).getLong("welcome_pc", 0);
        return gone >= 0 && gone < PC_MS;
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
            permsOnly = Prefs.device(act).getBoolean("welcome_resume_perms", false);
            Prefs.device(act).edit().remove("welcome_resume").remove("welcome_resume_perms").apply();
            setupDone = true;
            show(5, 0);
            post(() -> finishSetup(null));
            return;
        }
        if (start == 0 && onPc(act)) {
            permsOnly = Prefs.device(act).getBoolean("welcome_resume_perms", false);
            show(6, 0);
            return;
        }
        computerOnly = start == 6;
        news = start == WhatsNew.PAGE;
        permsOnly = false;
        layout = layoutWas = Prefs.tvos(act) ? "tvos" : "aura";
        styleWas = Prefs.of(act).getString(Prefs.TILE_STYLE, null);
        style = java.util.Arrays.asList(STYLES).contains(styleWas) ? styleWas : STYLES[0];
        show(start, 0);
    }

    /** The phone's or computer's permissions can make Android restart Aura: the page is kept for then. */
    private void keepPc(boolean on) {
        android.content.SharedPreferences d = Prefs.device(act);
        if (on) d.edit().putLong("welcome_pc", System.currentTimeMillis()).putBoolean("welcome_resume_perms", permsOnly).apply();
        else if (d.contains("welcome_pc")) d.edit().remove("welcome_pc").remove("welcome_resume_perms").apply();
    }

    /** Gone for good, over the home screen it has just shown. */
    private void finish() {
        Prefs.device(act).edit().putBoolean("welcomed", true).apply();
        keepPc(false);
        applyLate();
        removeCallbacks(poll);
        if (pairDrop != null) {
            pairDrop.stop();
            pairDrop = null;
        }
        page = -1;
        host.leaving();
        animate().alpha(0f).setDuration(Ui.calm() ? 320 : 700).setStartDelay(0).setInterpolator(Ui.SOFT).withEndAction(() -> {
            setVisibility(GONE);
            stage.removeAllViews();
            host.done();
        }).start();
    }

    /**
     * Setting Home up can wait: straight to the home screen, which needs none of it, and a word on
     * where to find it again. Not while Android's switches are being set: that ends by itself.
     */
    private void later() {
        if (setupBusy && !connecting) return;
        if (connecting) {
            connectionId++;
            connecting = setupBusy = false;
        }
        finish();
        if (!permsOnly && !setupDone) host.homeHint(act.getString(R.string.whenever_you_like_settings_home));
    }

    /** Home behind is made again with the choice, once the page has finished moving. */
    private void applySoon(String what) {
        if (late == null || what.equals("layout")) late = what;
        removeCallbacks(applying);
        if (Ui.calm()) applyLate();
        else postDelayed(applying, 800);
    }

    private final Runnable applying = this::applyLate;

    private void applyLate() {
        removeCallbacks(applying);
        String what = late;
        late = null;
        if (what != null) host.applied(what);
    }

    private String shownStyle() {
        return quick ? Prefs.tileStyle(act) : style;
    }

    // ---- keys --------------------------------------------------------------------------------

    /** Everything while it's open: arrows move, OK acts, Back goes a step back. */
    boolean key(int code) {
        if (page < 0) return true;
        if (onBack && Pad.isConfirm(code)) code = KeyEvent.KEYCODE_BACK;
        if (Pad.isBack(code)) {
            // the two ways of setting Home up lead back to the choice between them
            if (computerOnly && page == 6) {
                finish();
                return true;
            }
            if (connecting) {
                connectionId++;
                connecting = setupBusy = false;
            }
            if (setupBusy) return true;
            if (page == 4 && beforeHome < 0 || page == WhatsNew.PAGE) finish();
            else if (page == 1 && news) show(WhatsNew.PAGE, -1);
            else if (page > 0) show(page == 4 ? beforeHome : page == 7 ? 5 : page == 5 || page == 6 ? 4 : page == 3 && !quick ? 1 : page == 1 ? 8 : 0, -1);
            return true;
        }
        if (Pad.isConfirm(code)) {
            if (at >= 0 && at < actions.size()) actions.get(at).run();
            return true;
        }
        // up to Back, and down from it; down from a choice goes on to Continue
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP, down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (onBack) {
            if (down) focus(at);
            return true;
        }
        if (up && (horizontal || at == 0) && back.getVisibility() == VISIBLE) {
            onBack = true;
            back.requestFocus();
            return true;
        }
        if (down && (page == 8 || page == 1)) {
            focus(targets.size() - 1);
            return true;
        }
        int step = 0;
        if (horizontal) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) step = -1;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) step = 1;
        } else {
            if (code == KeyEvent.KEYCODE_DPAD_UP) step = -1;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) step = 1;
            // two buttons side by side under the steps
            int aside = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (aside != 0 && at + aside >= 0 && at + aside < targets.size()
                    && targets.get(at + aside).getParent() == targets.get(at).getParent()) step = aside;
        }
        if (step != 0) focus(Math.max(0, Math.min(targets.size() - 1, at + step)));
        return true;
    }

    private void focus(int i) {
        if (targets.isEmpty()) return;
        onBack = false;
        at = i;
        View target = targets.get(i);
        target.requestFocus();
        if (choosing != null) choosing.to(i);
    }

    // ---- pages -------------------------------------------------------------------------------

    /** On to page {@code p}: the words change places, the scene behind them only deepens. */
    private void show(int p, int dir) {
        View old = pageView;
        boolean calm = Ui.calm(), first = old == null;
        if (old != null) {
            old.animate().alpha(0f).translationY(calm ? 0f : Ui.dpf(dir < 0 ? 12 : -9)).setDuration(calm ? 90 : 150).setStartDelay(0)
                    .setInterpolator(Ui.SOFT).withEndAction(() -> stage.removeView(old)).start();
        }
        if (page == 7 && p != 7) {
            pairing = false;
            connectionId++;
        }
        if (p == 4 && dir > 0) beforeHome = page;
        page = p;
        keepPc(p == 6);
        setupError = false;
        grantReady = false;
        onBack = false;
        targets.clear();
        actions.clear();
        choosing = null;
        permRow = null;
        adbStateChip = null;
        removeCallbacks(poll);
        if (p != 6 && p != 7 && pairDrop != null) {
            pairDrop.stop();
            pairDrop = null;
        }
        lake.mood(p == 0 ? WelcomeLake.GREETING : p >= 4 && p <= 7 ? WelcomeLake.SETUP : WelcomeLake.CHOICES);
        home.show(p == 8 || p == 1 || p == 3, layout.equals("tvos"), shownStyle());
        home.news(p == WhatsNew.PAGE);
        boolean returns = p > 0 && p != WhatsNew.PAGE && !(computerOnly && p == 6) && !(p == 4 && beforeHome < 0);
        back.setVisibility(returns ? VISIBLE : INVISIBLE);
        back.animate().alpha(returns ? 1f : 0f).setDuration(calm ? 0 : 300).start();
        Plane v = p == 0 ? hello() : p == 8 ? layouts() : p == 1 ? looks() : p == 3 ? ready() : p == 4 ? homeWays() : p == 5 ? onTv() : p == 6 ? fromPc() : p == WhatsNew.PAGE ? news() : wireless();
        if (p == 5 || p == 6) postDelayed(poll, 1200);
        pageView = v;
        stage.addView(v, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.enter(first, dir < 0);
        int start = p == 5 ? setupStart() : p == 6 && grantReady || p == 0 && quick || p == 8 && layout.equals("tvos") ? 1
                : p == 1 ? Math.max(0, java.util.Arrays.asList(STYLES).indexOf(style)) : 0;
        at = Math.min(start, targets.size() - 1);
        v.post(() -> {
            if (page == p && pageView == v && !onBack && at >= 0 && at < targets.size()) focus(at);
        });
    }

    private Plane hello() {
        Plane p = new Plane(act);
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(R.string.welcome_home), 620, 55), wrap(0));
        TextView view = line(act.getString(R.string.welcome_view));
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, view.getTextSize() * 19.6f / 17.6f);
        col.addView(view, wrap(8));
        LinearLayout buttons = row();
        add(buttons, act.getString(R.string.get_started), () -> {
            quick = false;
            show(8, 1);
        });
        add(buttons, act.getString(R.string.welcome_keep), this::keepDefaults);
        col.addView(buttons, wrap(28));
        p.box(col, 69, 184, 822, 240, Gravity.START | Gravity.TOP);
        horizontal = true;
        return p;
    }

    /** Nothing to choose: whatever was chosen and then left is put back. */
    private void keepDefaults() {
        quick = true;
        boolean changed = !layoutWas.equals(Prefs.tvos(act) ? "tvos" : "aura")
                || !java.util.Objects.equals(styleWas, Prefs.of(act).getString(Prefs.TILE_STYLE, null));
        if (changed) {
            Prefs.setLayout(act, layoutWas);
            if (styleWas == null) Prefs.of(act).edit().remove(Prefs.TILE_STYLE).apply();
            else Prefs.of(act).edit().putString(Prefs.TILE_STYLE, styleWas).apply();
            applySoon("layout");
        }
        layout = layoutWas;
        askHome();
    }

    /** Android keeps Home and nothing lets Aura take it yet: straight to the ways to hand it over. */
    private void askHome() {
        show(!HomeRole.held(act) && (HomeRole.external(act) || HomeRole.needsSetup(act)
                && !Compat.granted(act, android.Manifest.permission.WRITE_SECURE_SETTINGS)) ? 4 : 3, 1);
    }

    /** After an update: what's new as three cards in the scene below, and how much the tidy-up let go of. */
    private Plane news() {
        Plane p = new Plane(act);
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(R.string.news_title), 640, 44), wrap(0));
        String here = act.getString(R.string.news_version, Updater.installed(act));
        long freed = Prefs.device(act).getLong(Safety.FREED, 0);
        if (freed >= 1_000_000) here += " " + act.getString(R.string.news_freed, android.text.format.Formatter.formatShortFileSize(act, freed));
        col.addView(line(here), wrap(7));
        LinearLayout buttons = row();
        add(buttons, act.getString(R.string.continue_word), this::finish);
        add(buttons, act.getString(R.string.news_try_style), () -> show(1, 1));
        col.addView(buttons, wrap(20));
        p.box(col, 69, 96, 822, 175, Gravity.START | Gravity.TOP);
        horizontal = true;
        return p;
    }

    /** The Home button while what's new is up: Home is right behind it. */
    void homePressed() {
        if (news && page >= 0) finish();
    }

    private Plane layouts() {
        Runnable go = () -> {
            boolean changed = Prefs.tvos(act) != layout.equals("tvos");
            Prefs.setLayout(act, layout);
            if (changed) applySoon("layout");
            show(1, 1);
        };
        return choice(R.string.welcome_layout, new int[]{R.string.welcome_grid, R.string.welcome_dock},
                new int[]{R.string.welcome_grid_line, R.string.welcome_dock_line},
                new int[]{R.drawable.ic_layout_grid, R.drawable.ic_layout_dock}, 132, layout.equals("tvos") ? 1 : 0, i -> {
                    layout = i == 1 ? "tvos" : "aura";
                    home.show(true, i == 1, style);
                }, go);
    }

    private Plane looks() {
        Runnable go = () -> {
            boolean changed = !style.equals(Prefs.tileStyle(act));
            Prefs.of(act).edit().putString(Prefs.TILE_STYLE, style).apply();
            if (changed) applySoon("tiles");
            if (news) finish();
            else askHome();
        };
        return choice(R.string.welcome_style, new int[]{R.string.tile_glass, R.string.tile_aurora, R.string.tile_original_short},
                new int[]{R.string.welcome_glass_line, R.string.welcome_aurora_line, R.string.welcome_original_line},
                null, 93, Math.max(0, java.util.Arrays.asList(STYLES).indexOf(style)), i -> {
                    style = STYLES[i];
                    home.show(true, layout.equals("tvos"), style);
                }, go);
    }

    private interface Pick {
        void to(int i);
    }

    /**
     * A choice in one row: moving along it tries each on the home screen below, OK takes the one it's
     * on, and so does Continue, beside it.
     */
    private Plane choice(int head, int[] names, int[] lines, int[] icons, float width, int now, Pick pick, Runnable go) {
        Plane p = new Plane(act);
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(head), 640, 44), wrap(0));
        final TextView line = line(act.getString(lines[now]));
        col.addView(line, wrap(7));

        final TextView[] each = new TextView[names.length];
        float wide = Ui.dpf(width);
        for (int i = 0; i < names.length; i++) {
            TextView t = each[i] = Ui.text(act, 15.4f, Ui.semibold, INK);
            t.setText(names[i]);
            t.setGravity(Gravity.CENTER);
            t.setFocusable(true);
            wide = Math.max(wide, t.getPaint().measureText(t.getText().toString()) + Ui.dpf(icons != null ? 58 : 34));
        }
        final int w = Math.round(wide), pad = Ui.dp(2.5f);
        FrameLayout box = new FrameLayout(act);
        GradientDrawable ground = pill(0xD60C2038, 22);
        ground.setStroke(Math.max(1, Ui.dp(.8f)), 0x42DBF2FF);
        box.setBackground(ground);
        box.setPadding(pad, pad, pad, pad);
        final View thumb = new View(act);
        thumb.setBackground(pill(INK, 20));
        box.addView(thumb, new LayoutParams(w, Ui.dp(39)));
        LinearLayout segments = row();
        box.addView(segments);
        final int[] chosen = {now};
        // a word is dark only as far as the light is under it, all the way along
        final Runnable ink = () -> {
            boolean lit = false;
            for (TextView t : each) lit |= t.hasFocus();
            for (int i = 0; i < each.length; i++) {
                float under = lit ? Math.max(0f, 1f - Math.abs(thumb.getTranslationX() - i * w) / w) : 0f;
                int color = Ui.mix(INK, NIGHT, under);
                each[i].setTextColor(color);
                Drawable icon = each[i].getCompoundDrawables()[0];
                if (icon != null) icon.setTint(color);
            }
        };
        final Runnable dress = () -> {
            boolean lit = false;
            for (TextView t : each) lit |= t.hasFocus();
            ((GradientDrawable) thumb.getBackground()).setColor(lit ? INK : 0x35FFFFFF);
            for (int i = 0; i < each.length; i++) each[i].setSelected(i == chosen[0]);
            ink.run();
        };
        final Pick choose = n -> {
            if (chosen[0] != n) {
                chosen[0] = n;
                line.setText(lines[n]);
                if (Ui.calm()) thumb.setTranslationX(n * w);
                else thumb.animate().translationX(n * w).setDuration(305).setInterpolator(Ui.EMPHASIZED).setUpdateListener(a -> ink.run()).start();
                pick.to(n);
            }
            dress.run();
        };
        for (int i = 0; i < each.length; i++) {
            final int n = i;
            if (icons != null) {
                each[i].setCompoundDrawables(glyph(icons[i], 16, INK), null, null, null);
                each[i].setCompoundDrawablePadding(Ui.dp(8));
                each[i].setPadding(Math.round((w - each[i].getPaint().measureText(each[i].getText().toString()) - Ui.dpf(24)) / 2), 0, 0, 0);
                each[i].setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            }
            segments.addView(each[i], new LinearLayout.LayoutParams(w, Ui.dp(39)));
            each[i].setOnFocusChangeListener((v, has) -> {
                if (has) choose.to(n);
                else dress.run();
            });
            // a pointer's click chooses too: nothing here can take focus while one is in use
            each[i].setOnClickListener(v -> {
                choose.to(n);
                focus(n);
            });
            targets.add(each[i]);
            actions.add(go);
        }
        thumb.setTranslationX(now * w);
        dress.run();
        choosing = n -> {
            if (n < each.length) choose.to(n);
        };
        LinearLayout buttons = row();
        buttons.addView(box);
        add(buttons, act.getString(R.string.continue_word), go);
        col.addView(buttons, wrap(20));
        p.box(col, 69, 110, 822, 175, Gravity.START | Gravity.TOP);
        horizontal = true;
        return p;
    }

    /** Home is Aura's already: all set. Where it isn't yet, Android is asked for it here. */
    private Plane ready() {
        Plane p = new Plane(act);
        boolean held = HomeRole.held(act), external = HomeRole.external(act), allPerms = Adb.essentialsGranted(act);
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(held ? R.string.youre_all_set : R.string.welcome_ask_home), 640, 44), wrap(0));
        col.addView(line(act.getString(held ? R.string.welcome_ready : R.string.welcome_ask_home_line)), wrap(7));
        LinearLayout buttons = row();
        Runnable unlock = () -> {
            permsOnly = true;
            show(4, 1);
        };
        if (held) {
            // on a plain Android TV, every extra is one step away too
            if (!allPerms && !external) add(buttons, act.getString(R.string.welcome_unlock_features), unlock);
            add(buttons, act.getString(R.string.start_watching), this::finish);
        } else {
            // the Home button still opens the old home screen: Android asks once, or Aura walks through TV/PC setup
            add(buttons, act.getString(R.string.welcome_make_default), () -> {
                permsOnly = false;
                if (HomeRole.external(act)) {
                    show(4, 1);
                    return;
                }
                if (HomeRole.needsSetup(act)) {
                    if (!HomeRole.enableRedirect(act)) {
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
            });
            add(buttons, act.getString(R.string.not_now), this::later);
            if (!external && !HomeRole.needsSetup(act) && !allPerms) add(buttons, act.getString(R.string.welcome_unlock_features), unlock);
        }
        col.addView(buttons, wrap(20));
        p.box(col, 69, 110, 822, 175, Gravity.START | Gravity.TOP);
        horizontal = true;
        return p;
    }

    // ---- making Aura home where Android keeps Home for its own launcher ----------------------

    /** Steps done on the "On this TV" page; Aura running through setup; finished. */
    private final TextView[] marks = new TextView[3];
    private TextView setupStatus, setupButton;
    private boolean setupBusy, setupDone, lastDev, lastUsb;
    private boolean computerOnly, permsOnly, setupError, connecting, grantReady;
    private int connectionId;

    /** While a setup page is open, its ticks follow Android's own switches as they're flipped. */
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if ((page != 5 && page != 6) || act.isDestroyed() || act.isFinishing()) return;
            refreshSetup();
            postDelayed(this, 1200);
        }
    };

    void pauseSetup() {
        removeCallbacks(poll);
    }

    void resumeSetup() {
        removeCallbacks(poll);
        if (page == 5 || page == 6) poll.run();
    }

    private boolean devOn() {
        return Adb.devOptionsSeen(act);
    }

    private boolean usbOn() {
        return Adb.debugging(act);
    }

    /** Google TV / Fire TV keep Home whatever is chosen, or any TV unlocking Aura's ADB permissions: the ways to do it once. */
    private Plane homeWays() {
        Plane p = new Plane(act);
        LinearLayout col = column(Gravity.START);
        boolean fire = Trouble.fireTv(act), external = HomeRole.external(act);
        col.addView(title(act.getString(permsOnly ? R.string.welcome_unlock_title : R.string.make_aura_your_home), 700, 44), wrap(0));
        String why = external ? act.getString(R.string.move_aura_internal)
                : permsOnly ? act.getString(R.string.welcome_unlock_sub)
                : fire ? act.getString(R.string.fire_setup_hint)
                : act.getString(R.string.keeps_the_home_button_whatever, HomeRole.other(act));
        TextView body = line(why.isEmpty() ? why : Character.toUpperCase(why.charAt(0)) + why.substring(1));
        body.setSingleLine(false);
        body.setMaxWidth(Ui.dp(600));
        body.setLineSpacing(Ui.dpf(3), 1f);
        col.addView(body, wrap(8));
        LinearLayout ways = row();
        if (external || fire) add(ways, act.getString(R.string.start_watching), this::later);
        if (!external) {
            if (!fire) add(ways, act.getString(R.string.on_this_tv), () -> show(5, 1));
            add(ways, act.getString(R.string.from_a_computer), () -> show(6, 1));
            if (fire) add(ways, act.getString(R.string.on_this_tv), () -> show(5, 1));
        }
        if (!external && !permsOnly && HomeRole.byHand(act)) {
            add(ways, act.getString(R.string.by_hand_in_accessibility), () -> {
                finish();
                String m = HomeRole.make(act);
                if (m != null) host.homeHint(m);
            });
        }
        if (!external && !fire) add(ways, act.getString(R.string.later), this::later);
        col.addView(ways, wrap(24));
        p.box(col, 69, 110, 822, 400, Gravity.START | Gravity.TOP);
        horizontal = true;
        return p;
    }

    /** The TV setting itself up, through USB debugging, the way a computer would: three steps that tick themselves off. */
    private Plane onTv() {
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(R.string.three_steps_once), 760, 36), wrap(0));
        col.addView(line(act.getString(R.string.each_one_ticks_itself_off)), wrap(6));
        // Fire TV words it its own way: the device's name in About, and ADB debugging
        boolean fire = Trouble.fireTv(act);
        col.addView(stepRow(0, act.getString(R.string.turn_on_developer_options),
                act.getString(fire ? R.string.fire_about_press_name : R.string.settings_system_about_press_ok),
                button(act.getString(R.string.open_about), () -> openSettings(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS))), wrap(24));
        col.addView(stepRow(1, act.getString(fire ? R.string.turn_on_adb_debugging : R.string.turn_on_usb_debugging),
                act.getString(fire ? R.string.fire_switch_on_adb_debugging : R.string.in_developer_options_switch_on_2),
                button(act.getString(R.string.developer_options), () -> openSettings(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))), wrap(14));
        setupButton = button(setupDone ? act.getString(R.string.start_watching) : act.getString(R.string.connect), this::connect);
        col.addView(stepRow(2, act.getString(R.string.let_aura_in),
                act.getString(R.string.android_asks_allow_usb_debugging), setupButton), wrap(14));
        if (permsOnly) col.addView(permRow = makePermBar(760), wrap(16));
        setupStatus = Ui.text(act, 14, Ui.medium, INK);
        setupStatus.setSingleLine(false);
        setupStatus.setMaxWidth(Ui.dp(760));
        col.addView(setupStatus, wrap(16));
        // some newer Google TVs have no plain USB debugging to connect through: wireless debugging, paired by code
        LinearLayout ways = row();
        if (fire) add(ways, act.getString(R.string.from_a_computer), () -> {
            if (!setupBusy) show(6, 1);
        });
        else if (Adb.wireless(act)) add(ways, act.getString(R.string.no_usb_debugging_use_wireless), () -> show(7, 1));
        add(ways, act.getString(R.string.later), this::later);
        col.addView(ways, wrap(14));
        lastDev = devOn();
        lastUsb = usbOn();
        refreshSetup();
        horizontal = false;
        Plane p = new Plane(act);
        p.box(col, 69, 92, 822, 428, Gravity.START | Gravity.TOP);
        return p;
    }

    /** A step: its number (a tick once done), what to do, and the button that takes you there. */
    private View stepRow(int i, String head, String how, View action) {
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setClipChildren(false);
        TextView mark = Ui.text(act, 13, Ui.bold, INK);
        mark.setGravity(Gravity.CENTER);
        mark.setText(String.valueOf(i + 1));
        mark.setBackground(pill(tint(.10f), 15));
        marks[i] = mark;
        r.addView(mark, new LinearLayout.LayoutParams(Ui.dp(30), Ui.dp(30)));
        LinearLayout words = column(Gravity.START);
        TextView h = Ui.text(act, 16, Ui.semibold, INK);
        Ui.fit(h, head, Ui.dpf(500), 16, 12);
        words.addView(h);
        TextView s = Ui.text(act, 12.5f, Ui.regular, soft());
        s.setSingleLine(false);
        s.setMaxLines(3);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        s.setText(how);
        words.addView(s, wrap(2));
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(Ui.dp(500), ViewGroup.LayoutParams.WRAP_CONTENT);
        wl.leftMargin = Ui.dp(16);
        wl.rightMargin = Ui.dp(24);
        r.addView(words, wl);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(Ui.dp(206), ViewGroup.LayoutParams.WRAP_CONTENT);
        if (action instanceof TextView) {
            TextView b = (TextView) action;
            b.setPadding(Ui.dp(8), Ui.dp(12), Ui.dp(8), Ui.dp(12));
            Ui.fit(b, b.getText(), Ui.dpf(190), 15, 11);
        }
        r.addView(action, al);
        return r;
    }

    private void mark(int i, boolean done) {
        if (marks[i] == null) return;
        if (Boolean.valueOf(done).equals(marks[i].getTag())) return;
        marks[i].setTag(done);
        marks[i].setText(done ? "✓" : String.valueOf(i + 1));
        marks[i].setTextColor(done ? 0xFF0B3D22 : INK);
        marks[i].setBackground(pill(done ? 0xFF7BE0A8 : tint(.16f), 15));
    }

    /** The first step still to do, for focus. */
    private int setupStart() {
        return setupDone || grantReady ? 2 : !devOn() ? 0 : !usbOn() ? 1 : 2;
    }

    /** The ticks and the line under them, from Android's switches; focus moves on as a step is done. */
    private void refreshSetup() {
        boolean dev = devOn(), usb = usbOn();
        refreshPermBar();
        if (adbStateChip != null) {
            adbStateChip.setText((usb ? "✓ " : "○ ") + act.getString(usb ? R.string.welcome_adb_on_chip : R.string.welcome_adb_off_chip));
            adbStateChip.setTextColor(usb ? GREEN : soft());
            GradientDrawable bg = pill(usb ? GREEN_WASH : tint(.10f), 11);
            adbStateChip.setBackground(bg);
        }
        if (page == 5) {
            mark(0, dev || setupDone);
            mark(1, dev && usb || setupDone);
            mark(2, setupDone);
            if (dev != lastDev || usb != lastUsb) setupError = false;
            if (!setupBusy && !setupDone && !setupError && !grantReady) {
                setupStatus.setText(!dev ? act.getString(R.string.start_with_step_1) : !usb ? act.getString(R.string.developer_options_are_on_now) : act.getString(R.string.ready_press_connect));
            }
            // a step just done here: on to the next one's button
            if (dev && !lastDev && at == 0) focus(usb ? 2 : 1);
            else if (usb && !lastUsb && at <= 1) focus(2);
        }
        if ((page == 6 || page == 5) && !setupDone && !setupBusy) {
            // A computer grant may predate this visit. Reading it never changes the owner's Home.
            boolean granted = granted();
            if (granted != grantReady) {
                grantReady = granted;
                setupError = false;
                setupButton.setText(act.getString(granted && permsOnly ? R.string.start_watching
                        : granted || (page == 6 && !permsOnly) ? R.string.home_activate
                        : permsOnly && page == 6 ? R.string.home_recheck : R.string.connect));
                setupStatus.setText(act.getString(granted
                        ? (permsOnly ? R.string.welcome_perm_ready_done : R.string.home_grant_ready)
                        : page == 6 ? R.string.waiting_for_the_computer : R.string.ready_press_connect));
                // the one button left to press, wherever the highlight was left
                if (granted && page == 5) focus(2);
                else if (granted && at == 0) focus(1);
            }
        }
        lastDev = dev;
        lastUsb = usb;
    }

    /** What this visit came for is there: every permission, or the one Home needs. */
    private boolean granted() {
        return !HomeRole.external(act) && (permsOnly ? Adb.essentialsGranted(act)
                : Compat.granted(act, android.Manifest.permission.WRITE_SECURE_SETTINGS));
    }

    private String permsShown = "";

    private static String permState(List<Adb.PermStatus> items) {
        StringBuilder b = new StringBuilder();
        for (Adb.PermStatus ps : items) b.append(ps.id).append(ps.granted ? '+' : '-');
        return b.toString();
    }

    /** Creates a self-wrapping bar of live permission status chips constrained within {@code maxWidthDp}. */
    private LinearLayout makePermBar(int maxWidthDp) {
        LinearLayout bar = column(Gravity.START);
        bar.setTag(maxWidthDp);
        populatePermBar(bar, maxWidthDp);
        return bar;
    }

    private void refreshPermBar() {
        if (permRow == null || permsShown.equals(permState(Adb.audit(act)))) return;
        int maxWidthDp = permRow.getTag() instanceof Integer ? (Integer) permRow.getTag() : 500;
        populatePermBar(permRow, maxWidthDp);
    }

    private void populatePermBar(LinearLayout bar, int maxWidthDp) {
        List<Adb.PermStatus> items = Adb.audit(act);
        permsShown = permState(items);
        bar.removeAllViews();
        int maxPx = Ui.dp(maxWidthDp);
        int gap = Ui.dp(6);
        LinearLayout line = new LinearLayout(act);
        line.setGravity(Gravity.CENTER_VERTICAL);
        int used = 0;
        for (Adb.PermStatus ps : items) {
            TextView chip = Ui.text(act, 11f, Ui.medium, ps.granted ? GREEN : soft());
            chip.setText((ps.granted ? "✓ " : "○ ") + ps.label);
            chip.setPadding(Ui.dp(8), Ui.dp(3), Ui.dp(8), Ui.dp(3));
            GradientDrawable bg = pill(ps.granted ? GREEN_WASH : tint(.10f), 9);
            chip.setBackground(bg);
            chip.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
            int w = chip.getMeasuredWidth();
            if (used > 0 && used + gap + w > maxPx) {
                bar.addView(line, wrap(bar.getChildCount() == 0 ? 0 : 5));
                line = new LinearLayout(act);
                line.setGravity(Gravity.CENTER_VERTICAL);
                used = 0;
            }
            LinearLayout.LayoutParams cl = wrap(0);
            if (used > 0) cl.leftMargin = gap;
            line.addView(chip, cl);
            used += (used > 0 ? gap : 0) + w;
        }
        if (line.getChildCount() > 0) bar.addView(line, wrap(bar.getChildCount() == 0 ? 0 : 5));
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
                HomeKeys.cancelTvHomePass();
            }
        }
    }

    private void activateHome() {
        if (setupDone) {
            finish();
            return;
        }
        if (setupBusy || (page != 5 && page != 6)) return;
        refreshSetup();
        if (!grantReady) {
            int[] counts = Adb.auditCounts(act);
            setupStatus.setText(permsOnly ? act.getString(R.string.welcome_perms_status, counts[0], counts[1])
                    : act.getString(R.string.waiting_for_the_computer));
            return;
        }
        if (permsOnly) {
            setupDone = true;
            finish();
            return;
        }
        setupDone = HomeRole.enableRedirect(act);
        setupError = !setupDone;
        setupStatus.setText(act.getString(setupDone ? R.string.done_home_now_opens_aura
                : R.string.home_couldnt_be_handed_over));
        setupButton.setText(act.getString(setupDone ? R.string.start_watching : R.string.try_again));
        if (page == 5) refreshSetup();
    }

    /** Connect to the TV's own debugging, Android asking once; then every extra switched on, Home first. */
    private void connect() {
        if (setupDone) {
            finish();
            return;
        }
        if (setupBusy) return;
        if (grantReady) {
            activateHome();
            return;
        }
        setupError = false;
        if (!usbOn() && !Trouble.fireTv(act)) {
            setupStatus.setText(!devOn() ? act.getString(R.string.developer_options_first_step_1) : act.getString(R.string.switch_on_usb_debugging_first));
            return;
        }
        if (selfLinkNext) {
            selfLinkNext = false;
            if (askSelfLink()) return;
        }
        connecting = setupBusy = true;
        final int request = ++connectionId;
        setupStatus.setText(act.getString(R.string.android_is_asking_on_the));
        new SafeThread(() -> {
            String r = Adb.connect(act);
            act.runOnUiThread(() -> {
                if (request != connectionId || page != 5 || act.isDestroyed()) return;
                connecting = false;
                if (r.equals(Adb.OK) || r.equals(Adb.OPEN_DOOR) || r.equals(Adb.ONCE)) {
                    switchOn();
                    return;
                }
                setupBusy = false;
                setupError = true;
                // shut to its own apps: the TV's own question opens a way round it, said first, asked
                // on the next press
                selfLinkNext = r.equals(Adb.SHUT) && !selfLinkNone;
                setupStatus.setText(act.getString(r.equals(Adb.DENIED) ? Trouble.fireTv(act) ? R.string.fire_debugging_closed : R.string.android_didnt_let_aura_in_2
                        : selfLinkNext ? R.string.self_link_first
                        : r.equals(Adb.SHUT) ? R.string.debugging_shut_to_apps
                        : Trouble.fireTv(act) ? R.string.fire_debugging_no_answer
                        : r.equals(Adb.OFF) ? R.string.aura_cant_reach_debugging_yet
                        : R.string.couldnt_connect_try_again_in));
                // nothing more to try here: on to the button that does it
                if (r.equals(Adb.SHUT) && !selfLinkNext && Trouble.fireTv(act) && at == 2) focus(3);
            });
        }, "welcome-connect", () -> {
            if (request != connectionId || page != 5 || act.isDestroyed()) return;
            connecting = setupBusy = false;
            setupError = true;
            setupStatus.setText(act.getString(Trouble.fireTv(act) ? R.string.fire_debugging_no_answer
                    : R.string.couldnt_connect_try_again_in));
        }).start();
    }

    /** The next Connect asks the TV for {@link SelfLink} first; turned down once already; a TV that can't ask. */
    private boolean selfLinkNext, selfLinkRefused, selfLinkNone;

    /** Puts the TV's connection request up; false when there's nothing to ask. */
    private boolean askSelfLink() {
        try {
            android.content.Intent q = SelfLink.question(act);
            if (q == null) return false;
            act.startActivityForResult(q, SelfLink.REQUEST);
        } catch (RuntimeException e) {
            // a TV without that screen
            selfLinkNone = selfLinkRefused = true;
            selfLinkAnswered(false);
        }
        return true;
    }

    /** The TV's connection request answered: on with connecting, or over to a phone or computer. */
    void selfLinkAnswered(boolean yes) {
        if (page != 5 || setupBusy || setupDone) return;
        if (yes) {
            connect();
            return;
        }
        // Cancel is the first button Down reaches: once may be a slip, so it's said again; after that,
        // over to a phone or computer, with Connect still there to ask
        boolean again = selfLinkRefused;
        selfLinkRefused = true;
        selfLinkNext = !selfLinkNone;
        setupError = true;
        setupStatus.setText(act.getString(again ? R.string.debugging_shut_to_apps : R.string.self_link_first));
        if (again && Trouble.fireTv(act)) focus(3);
    }

    /** Setup's steps, counted on the line; Android restarts Aura at the very end, and the welcome comes back to say it's done. */
    private void switchOn() {
        final boolean home = !permsOnly;
        Adb.runSetup(act, home, new Adb.Progress() {
            @Override
            public void step(int i, int n, String name) {
                String now = act.getString(R.string.switching_everything_on) + "  ·  " + act.getString(R.string.n_of_m, i + 1, n)
                        + "  ·  " + name
                        + (name.equals(act.getString(R.string.adb_speed)) ? "  ·  " + act.getString(R.string.about_a_minute) : "");
                if (setupStatus == null) return;
                act.runOnUiThread(() -> {
                    if (setupStatus != null) setupStatus.setText(now);
                    refreshPermBar();
                });
            }

            @Override
            public void restarting(int ok, int n, List<String> failed) {
                android.content.SharedPreferences.Editor ed = Prefs.device(act).edit().putBoolean("welcome_resume", true).putBoolean("welcome_resume_perms", !home);
                if (home && !HomeRole.held(act)) {
                    HomeKeys.setTakeover(act, true);
                    ed.putBoolean("home_takeover", true).putBoolean("keys_wanted", true);
                }
                ed.commit();
            }

            @Override
            public void done(int ok, int n, List<String> failed) {
                act.runOnUiThread(() -> {
                    Prefs.device(act).edit().remove("welcome_resume").remove("welcome_resume_perms").apply();
                    setupBusy = false;
                    finishSetup(failed);
                });
            }
        });
    }

    private void finishSetup(List<String> failed) {
        // granted now: should the service still be off, Aura switches it on itself
        // (asked only for permissions, Home stays with whoever has it)
        setupDone = permsOnly || HomeRole.enableRedirect(act);
        if (page == 7) {
            // back on the checklist, every step ticked, saying how it went
            show(5, -1);
            finishSetup(failed);
            return;
        }
        if (page != 5) return;
        grantReady = granted();
        int[] counts = Adb.auditCounts(act);
        setupError = !setupDone;
        setupStatus.setText(!setupDone ? act.getString(R.string.home_couldnt_be_handed_over)
                : failed == null || failed.isEmpty() ? permsOnly && !grantReady ? act.getString(R.string.welcome_perms_status, counts[0], counts[1])
                : act.getString(permsOnly ? R.string.welcome_perm_ready_done : R.string.done_home_now_opens_aura_2)
                : act.getString(R.string.done_not_switched_on, android.text.TextUtils.join(", ", failed)));
        setupButton.setText(setupDone ? act.getString(R.string.start_watching) : act.getString(R.string.try_again));
        refreshSetup();
        focus(targets.indexOf(setupButton));
        // Keep stock Home available throughout onboarding, including the first physical test.
    }

    private Drop pairDrop;
    private boolean pairing;

    /**
     * Wireless debugging (Android 11+): the TV shows a pairing code in a dialog that closes as soon
     * as you leave it, so the code is typed on the phone, from a QR code, while the dialog stays open.
     */
    private Plane wireless() {
        Plane p = new Plane(act);
        pairDrop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onPairCode(String code) {
                pairWith(code);
            }
        });
        String url = pairDrop.only("/pair").start();
        phone(p, url != null ? Qr.tryEncode(url + "/pair") : null);
        LinearLayout col = column(Gravity.START);
        col.addView(title(act.getString(R.string.pair_with_a_code), 530, 36), wrap(0));
        steps(col, act.getString(R.string.developer_options_switch_on_wireless),
                act.getString(R.string.choose_pair_device_with_pairing),
                url != null ? act.getString(R.string.scan_this_with_your_phone) : act.getString(R.string.connect_the_tv_to_wi_2));
        setupStatus = status(act.getString(R.string.waiting_for_the_code));
        col.addView(setupStatus, wrap(18));
        LinearLayout buttons = row();
        add(buttons, act.getString(R.string.developer_options), () -> openSettings(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        add(buttons, act.getString(R.string.later), this::later);
        col.addView(buttons, wrap(22));
        beside(p, col);
        horizontal = true;
        return p;
    }

    /** The code to scan, on the right, and what to do beside it. */
    private void phone(Plane p, Qr qr) {
        if (qr != null) p.put(new SettingsPanel.Code(act, qr), 667, 158, 224, 224);
    }

    private void beside(Plane p, View col) {
        p.box(col, 69, 92, 552, 428, Gravity.START | Gravity.TOP);
    }

    private void steps(LinearLayout col, String... steps) {
        for (int i = 0; i < steps.length; i++) {
            LinearLayout one = new LinearLayout(act);
            TextView n = Ui.text(act, 14.5f, Ui.semibold, soft());
            n.setText(String.valueOf(i + 1));
            one.addView(n, new LinearLayout.LayoutParams(Ui.dp(24), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView t = Ui.text(act, 14.5f, Ui.medium, INK);
            t.setSingleLine(false);
            t.setMaxWidth(Ui.dp(488));
            t.setLineSpacing(Ui.dpf(3), 1f);
            t.setText(steps[i]);
            one.addView(t);
            col.addView(one, wrap(i == 0 ? 18 : 11));
        }
    }

    private TextView status(String s) {
        TextView t = Ui.text(act, 14, Ui.medium, soft());
        t.setSingleLine(false);
        t.setMaxWidth(Ui.dp(512));
        t.setText(s);
        return t;
    }

    /** The code from the phone: paired in the background (the dialog is still open on the TV), then set up as on page one. */
    private void pairWith(String code) {
        if (pairing || page != 7 || setupBusy) return;
        final int request = ++connectionId;
        pairing = true;
        setupStatus.setText(act.getString(R.string.pairing_with_the_tv));
        new SafeThread(() -> {
            String r = Adb.pair(act, code);
            act.runOnUiThread(() -> {
                if (page != 7 || request != connectionId || act.isDestroyed()) return;
                pairing = false;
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
            if (page != 7 || request != connectionId || act.isDestroyed()) return;
            pairing = false;
            setupStatus.setText(act.getString(R.string.pairing_didnt_finish_try_again));
        }).start();
    }

    /** A phone or a computer grants permission (SetupPage, behind the code). The owner still chooses whether to activate Home here. */
    private Plane fromPc() {
        Plane p = new Plane(act);
        if (pairDrop != null) pairDrop.stop();
        pairDrop = new Drop(act, new Drop.Quiet()).only(SetupPage.ROUTES);
        String url = pairDrop.start();
        phone(p, url != null ? Qr.tryEncode(url + SetupPage.ROUTES[0]) : null);
        LinearLayout col = column(Gravity.START);
        adbStateChip = Ui.text(act, 11, Ui.semibold, soft());
        adbStateChip.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        col.addView(adbStateChip, wrap(0));
        col.addView(title(act.getString(R.string.finish_elsewhere), 530, 36), wrap(8));
        steps(col, act.getString(Trouble.fireTv(act) ? R.string.fire_pc_steps : R.string.on_the_tv_switch_on),
                url == null ? act.getString(R.string.connect_the_tv_to_wi_2)
                        : act.getString(R.string.scan_or_open, url.substring(url.indexOf("//") + 2) + SetupPage.ROUTES[0]),
                act.getString(R.string.allow_the_question_the_tv));
        if (permsOnly) col.addView(permRow = makePermBar(512), wrap(14));
        setupStatus = status(act.getString(setupDone ? R.string.done_home_now_opens_aura : R.string.waiting_for_the_computer));
        col.addView(setupStatus, wrap(16));
        LinearLayout buttons = row();
        add(buttons, act.getString(Adb.devOptionsOn(act) ? R.string.developer_options : R.string.open_about), () -> openSettings(Adb.devOptionsOn(act)
                ? android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS : android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS));
        setupButton = add(buttons, act.getString(setupDone || (grantReady && permsOnly) ? R.string.start_watching
                : permsOnly ? R.string.home_recheck : R.string.home_activate), this::activateHome);
        add(buttons, act.getString(R.string.later), this::later);
        col.addView(buttons, wrap(20));
        beside(p, col);
        refreshSetup();
        horizontal = true;
        return p;
    }

    // ---- pieces ------------------------------------------------------------------------------

    private static int tint(float a) {
        return INK & 0x00FFFFFF | Math.round(255 * a) << 24;
    }

    private static int soft() {
        return Ui.highContrast ? INK : SOFT;
    }

    private Drawable glyph(int id, float size, int color) {
        Drawable d = act.getDrawable(id).mutate();
        d.setTint(color);
        d.setBounds(0, 0, Ui.dp(size), Ui.dp(size));
        return d;
    }

    private static final float W = 960, H = 540;

    /**
     * A page, laid out on 960 x 540 and scaled to the screen: what stands clear of the cabin on one
     * TV does on every other.
     */
    private static final class Plane extends FrameLayout {
        private final FrameLayout in;

        Plane(Context c) {
            super(c);
            setClipChildren(false);
            in = new FrameLayout(c);
            in.setClipChildren(false);
            addView(in, new LayoutParams(Ui.dp(W), Ui.dp(H), Gravity.CENTER));
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            super.onMeasure(ws, hs);
            float k = Math.min(getMeasuredWidth() / Ui.dpf(W), getMeasuredHeight() / Ui.dpf(H));
            in.setScaleX(k);
            in.setScaleY(k);
        }

        <T extends View> T put(T v, float x, float y, float w, float h) {
            LayoutParams l = new LayoutParams(Ui.dp(w), Ui.dp(h));
            l.leftMargin = Ui.dp(x);
            l.topMargin = Ui.dp(y);
            in.addView(v, l);
            return v;
        }

        /** {@code v} as large as it likes, made smaller only when a long translation wouldn't fit the box. */
        void box(View v, float x, float y, float w, float h, int gravity) {
            FrameLayout f = new FrameLayout(getContext()) {
                @Override
                protected void onMeasure(int ws, int hs) {
                    int bw = MeasureSpec.getSize(ws), bh = MeasureSpec.getSize(hs);
                    int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                    v.measure(free, free);
                    int mw = Math.max(1, v.getMeasuredWidth()), mh = Math.max(1, v.getMeasuredHeight());
                    float s = Math.min(1f, Math.min(bw / (float) mw, bh / (float) mh));
                    v.setPivotX((gravity & Gravity.END) == Gravity.END ? mw : 0f);
                    v.setPivotY((gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.CENTER_VERTICAL ? mh / 2f : 0f);
                    v.setScaleX(s);
                    v.setScaleY(s);
                    setMeasuredDimension(bw, bh);
                }
            };
            f.setClipChildren(false);
            f.addView(v, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, gravity));
            put(f, x, y, w, h);
        }

        void enter(boolean first, boolean back) {
            boolean calm = Ui.calm();
            setAlpha(0f);
            if (!calm) setTranslationY(Ui.dpf(back ? -9 : first ? 10 : 13));
            // the words before are gone by then: two titles never lie over each other
            animate().alpha(1f).translationY(0f).setDuration(calm ? 180 : first ? 810 : 520).setStartDelay(first ? 0 : calm ? 90 : 145)
                    .setInterpolator(WelcomeHome.GLIDE).start();
        }
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(act);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setClipChildren(false);
        l.setClipToPadding(false);
        return l;
    }

    private TextView add(LinearLayout row, String text, Runnable run) {
        TextView b = button(text, run);
        LinearLayout.LayoutParams l = wrap(0);
        l.leftMargin = row.getChildCount() == 0 ? 0 : Ui.dp(12);
        row.addView(b, l);
        return b;
    }

    private TextView button(String text, Runnable run) {
        TextView b = Ui.text(act, 15.4f, Ui.semibold, INK);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(23), Ui.dp(12), Ui.dp(23), Ui.dp(12));
        b.setMinWidth(Ui.dp(112));
        b.setFocusable(true);
        GradientDrawable idle = pill(0x2EC5E5FF, 24), lit = pill(INK, 24);
        idle.setStroke(Math.max(1, Ui.dp(.8f)), 0x29FFFFFF);
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(has ? lit : idle);
            b.setTextColor(has ? NIGHT : INK);
            float sc = has && !Ui.reduceMotion ? 1.025f : 1f;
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

    private TextView title(String s, float room, float size) {
        TextView t = Ui.text(act, size, Ui.medium, INK);
        t.setIncludeFontPadding(true);
        t.setLetterSpacing(-0.03f);
        Ui.fit(t, s, Ui.dpf(room), size, 24);
        return t;
    }

    private TextView line(String s) {
        TextView t = Ui.text(act, 17.6f, Ui.regular, soft());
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

    private static LinearLayout.LayoutParams wrap(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(top);
        return p;
    }

    private static GradientDrawable pill(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Ui.dpf(radiusDp));
        return g;
    }
}

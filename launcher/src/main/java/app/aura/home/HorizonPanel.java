package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.media.session.MediaController;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Quick controls: what's playing, three buttons, and the sleep timer and the sound, on one narrow
 * card. It's laid out once as it opens; what plays only changes the words on it after that.
 */
final class HorizonPanel extends GlassFrame {
    /** Its height with a film on it and an episode after that, in dp. */
    private static final int FULL = 478;
    private static final int WIDTH = 350;
    private static final float[] SPEEDS = {1f, 1.25f, 1.5f};
    static final long SKIP_MS = 10_000;
    /** Every jump and every start makes a film wait a moment: only after this is something the matter. */
    private static final long STUCK_MS = 2_500;

    final float textScale = Ui.textScale;
    final Horizon timeline;
    final Action timer, sound, night, all, link;
    final Tile mute, hush, off, device, speed;
    /** Presses the app's own Skip button. */
    Runnable onSkip;
    private String skipApp, skipSays;
    /** Where the row under the film leads back to, or -1. */
    private long wayBack = -1;
    final Round back, pause, forward;
    final Pad next;
    private final TextView title, fallback, clockText;
    private final FrameLayout dateRow;
    private final LinearLayout card;
    private final View nightLine;
    private final LinearLayout linkTray;
    private final ImageView linkMark;
    private final Link watch;
    private Link.Now net;
    private long waitingSince;
    private final TextView cardApp, cardTitle, at, ends, nextSub;
    private final TextView nextName;
    private final ImageView nextArt, nextIcon;
    private final Bar bar;
    private final Horizon.Mark mark;
    private final AuraVista surface;
    private final Level meter;
    private final float k;
    private boolean inputs = true, touched;
    private int column = 1;

    /** What's on the card, or null; the player itself is asked nothing it hasn't reported. */
    private Player film;
    private NextUp.Episode following;
    /** Where skipping has got to, until the player has caught up with it. */
    private long aim = -1, aimAt;
    private float wanted = 1f;

    HorizonPanel(Context c) {
        super(c, null, 26, 0f);
        plainColor = AuraVista.INK;
        edgeStrength = .54f;
        setClickable(true);
        setFocusable(false);
        k = Math.min(1f, Ui.clampH(FULL) / (float) FULL);
        // as tall as what's on it: left to itself it would ask for all the height there is
        surface = new AuraVista(c, true) {
            @Override
            protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.getMode(h) == MeasureSpec.EXACTLY ? h : MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY));
            }
        };
        addView(surface, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(Ui.dp(18), high(17), Ui.dp(18), high(18));
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        mark = new Horizon.Mark(c);
        head.addView(mark, new LinearLayout.LayoutParams(Ui.dp(28), Ui.dp(28)));
        title = Ui.text(c, 20, Ui.semibold, Ui.IVORY);
        title.setText(R.string.quick_controls_title);
        title.setLetterSpacing(-.018f);
        title.setPadding(Ui.dp(10), 0, Ui.dp(8), 0);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.shrinkToWidth(title, 11);
        head.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        linkMark = ControlCenter.icon(c, R.drawable.ic_wifi);
        linkMark.setImageAlpha(190);
        LinearLayout.LayoutParams lm = new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16));
        lm.rightMargin = Ui.dp(8);
        head.addView(linkMark, lm);
        clockText = Ui.text(c, 14, Ui.semibold, Horizon.accent());
        head.addView(clockText);
        body.addView(head, line(32));

        // only when something's the matter with the connection, or the film waits for it
        watch = new Link(c);
        linkTray = new LinearLayout(c);
        linkTray.setOrientation(LinearLayout.VERTICAL);
        linkTray.setClipChildren(false);
        link = row(linkTray, R.drawable.ic_wifi, R.string.wi_fi, 0xffc05f6c, false, 48);
        link.name.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        linkTray.setVisibility(GONE);
        body.addView(linkTray, below(9));

        // nothing playing: the day, or the sleep timer's own line when one is set or being chosen
        dateRow = new FrameLayout(c);
        dateRow.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        timeline = new Horizon(c);
        fallback = Ui.text(c, 14, Ui.medium, 0xffc8c9ce);
        fallback.setGravity(Gravity.CENTER_VERTICAL);
        Ui.shrinkToWidth(fallback, 11);
        dateRow.addView(fallback, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        dateRow.addView(timeline, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(48), Gravity.CENTER));
        body.addView(dateRow, line(52));

        // ---- what's playing
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(Ui.dp(15), high(12), Ui.dp(15), high(7));
        cardApp = Ui.text(c, 12, Ui.medium, 0xffbfc3ca);
        cardApp.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(cardApp);
        cardTitle = Ui.text(c, 17, Ui.semibold, Ui.IVORY);
        cardTitle.setEllipsize(TextUtils.TruncateAt.END);
        cardTitle.setPadding(0, Ui.dp(2), 0, high(9));
        card.addView(cardTitle);
        bar = new Bar(c);
        card.addView(bar, line(4));
        LinearLayout keys = new LinearLayout(c);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.setClipChildren(false);
        at = Ui.text(c, 12, Ui.medium, 0xffbfc3ca);
        Ui.shrinkToWidth(at, 9);
        keys.addView(at, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        back = new Round(c, R.drawable.ic_back10, 23);
        pause = new Round(c, R.drawable.ic_pause, 19);
        forward = new Round(c, R.drawable.ic_forward10, 23);
        for (Round r : new Round[]{back, pause, forward}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(high(42), high(42));
            p.leftMargin = p.rightMargin = Ui.dp(2);
            keys.addView(r, p);
        }
        ends = Ui.text(c, 12, Ui.semibold, Horizon.accent());
        ends.setGravity(Gravity.END);
        Ui.shrinkToWidth(ends, 9);
        keys.addView(ends, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        card.addView(keys, below(4));

        next = new Pad(c, null, 13, 0);
        next.quickFocus();
        next.focusScale = 1.018f;
        next.plainColor = 0x0fffffff;
        next.edgeLight = Ui.highContrast;
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(6), 0, Ui.dp(12), 0);
        nextArt = new ImageView(c);
        nextArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        nextArt.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        nextArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(8));
            }
        });
        nextArt.setClipToOutline(true);
        row.addView(nextArt, new LinearLayout.LayoutParams(Ui.dp(62), high(35)));
        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Ui.dp(11), 0, Ui.dp(8), 0);
        nextName = next.tint(Ui.text(c, 13.5f, Ui.semibold, Ui.IVORY), 1f);
        Ui.shrinkToWidth(nextName, 11);
        nextSub = next.tint(Ui.text(c, 11.5f, Ui.medium, Ui.IVORY), .74f);
        nextSub.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(nextName);
        words.addView(nextSub);
        row.addView(words, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        nextIcon = next.tint(ControlCenter.icon(c, R.drawable.ic_next), 1f);
        row.addView(nextIcon, new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        next.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams nl = line(47);
        nl.topMargin = high(5);
        // a little wider than the words above it, so its picture sits in the card's own corner
        nl.leftMargin = nl.rightMargin = -Ui.dp(9);
        card.addView(next, nl);
        body.addView(card, below(9));

        // ---- three buttons
        LinearLayout tiles = new LinearLayout(c);
        tiles.setClipChildren(false);
        mute = new Tile(c, R.drawable.ic_volume_off, R.string.quick_mute, 0xffc05f6c);
        // where the TV can even its sound out itself, that button takes Mute's place: OK on the sound's row mutes
        hush = new Tile(c, R.drawable.ic_night_sound, R.string.night_sound, 0xff7f6ac4);
        off = new Tile(c, R.drawable.ic_screen_off, R.string.screen_off, 0xff5a6b96);
        device = new Tile(c, R.drawable.ic_hdmi, R.string.inputs_2, 0xff2b8c85);
        speed = new Tile(c, 0, R.string.quick_speed, 0xff3c8f9c);
        for (Tile t : new Tile[]{mute, hush, off, device, speed}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
            if (t != mute && t != hush) p.leftMargin = Ui.dp(8);
            tiles.addView(t, p);
        }
        LinearLayout.LayoutParams tl = line(63);
        tl.topMargin = high(8);
        body.addView(tiles, tl);

        // ---- the two that slide, and Night Glass when there's room for it
        meter = new Level(c);
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.VERTICAL);
        tray.setClipChildren(false);
        tray.setBackground(pane(0x10ffffff, 0x10ffffff));
        timer = row(tray, R.drawable.ic_moon, R.string.sleep_timer, 0xff7f6ac4, true, 49);
        divider(tray);
        sound = row(tray, R.drawable.ic_volume, R.string.sound, 0xff4580d8, true, 49);
        nightLine = divider(tray);
        night = row(tray, R.drawable.ic_night_view, R.string.night_glass, 0xffbb7746, false, 49);
        body.addView(tray, below(8));

        all = row(body, R.drawable.ic_room_controls, R.string.control_center_2, 0xff2f877e, false, 46);
        ((LinearLayout.LayoutParams) all.getLayoutParams()).topMargin = high(8);
        all.value.setVisibility(GONE);

        back.onClick = () -> skip(-1);
        forward.onClick = () -> skip(1);
        pause.onClick = this::playPause;
        speed.onClick = this::faster;
        next.onClick = this::useNext;
        hush.onClick = this::hush;
        hush.setVisibility(GONE);
        card.setVisibility(GONE);
        speed.setVisibility(GONE);
    }

    private int high(float dp) {
        return Math.round(Ui.dpf(dp) * k);
    }

    private LinearLayout.LayoutParams line(int height) {
        return new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, high(height));
    }

    private LinearLayout.LayoutParams below(int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        p.topMargin = high(gap);
        return p;
    }

    private static GradientDrawable pane(int from, int to) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{from, to});
        d.setCornerRadius(Ui.dpf(17));
        d.setStroke(Ui.hair(), 0x17ffffff);
        return d;
    }

    private static View divider(LinearLayout group) {
        View line = new View(group.getContext());
        line.setBackgroundColor(0x1cffffff);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.hair());
        params.leftMargin = Ui.dp(59);
        params.rightMargin = Ui.dp(16);
        group.addView(line, params);
        return line;
    }

    static final class Action extends Pad {
        final TextView name, value;
        final ImageView glyph;

        Action(Context c, int icon, int label, int color) {
            super(c, null, 17, 0);
            quickFocus();
            focusScale = 1.018f;
            plainColor = 0;
            edgeLight = Ui.highContrast;
            glyph = ControlCenter.icon(c, icon);
            AuraVista.badge(glyph, color, 6, 10);
            name = tint(Ui.text(c, 16, Ui.semibold, Ui.IVORY), 1f);
            name.setText(label);
            Ui.shrinkToWidth(name, 12);
            value = tint(Ui.text(c, 12, Ui.medium, Ui.IVORY), .76f);
            Ui.shrinkToWidth(value, 10);
            value.setPadding(0, Ui.dp(1), 0, 0);
        }
    }

    /** One of the three buttons: its badge, and what it does under it. */
    static final class Tile extends Pad {
        final TextView name, badgeText;
        final ImageView glyph;

        Tile(Context c, int icon, int label, int color) {
            super(c, null, 17, 0);
            quickFocus();
            focusScale = 1.03f;
            plainColor = 0x10ffffff;
            edgeStrength = .4f;
            LinearLayout in = new LinearLayout(c);
            in.setOrientation(LinearLayout.VERTICAL);
            in.setGravity(Gravity.CENTER);
            glyph = icon != 0 ? ControlCenter.icon(c, icon) : new ImageView(c);
            badgeText = icon != 0 ? null : Ui.text(c, 12, Ui.bold, 0xffffffff);
            if (badgeText == null) {
                AuraVista.badge(glyph, color, 6, 10);
                in.addView(glyph, new LinearLayout.LayoutParams(Ui.dp(31), Ui.dp(31)));
            } else {
                badgeText.setGravity(Gravity.CENTER);
                badgeText.setBackground(AuraVista.badge(color, 10));
                badgeText.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                in.addView(badgeText, new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(31)));
            }
            name = tint(Ui.text(c, 12.5f, Ui.semibold, Ui.IVORY), 1f);
            name.setText(label);
            name.setGravity(Gravity.CENTER);
            Ui.shrinkToWidth(name, 9);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(4);
            p.leftMargin = p.rightMargin = Ui.dp(5);
            in.addView(name, p);
            addView(in, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
    }

    /** One of the player's own buttons. */
    static final class Round extends Pad {
        final ImageView glyph;

        Round(Context c, int icon, int size) {
            super(c, null, 21, 0);
            quickFocus();
            focusScale = 1.04f;
            plainColor = 0;
            edgeLight = Ui.highContrast;
            glyph = tint(ControlCenter.icon(c, icon), 1f);
            addView(glyph, new LayoutParams(Ui.dp(size), Ui.dp(size), Gravity.CENTER));
        }

        void set(int icon, int says) {
            glyph.setImageResource(icon);
            setContentDescription(getContext().getString(says));
        }
    }

    private Action row(LinearLayout body, int icon, int label, int color, boolean step, int height) {
        Context c = getContext();
        Action pad = new Action(c, icon, label, color);
        LinearLayout content = new LinearLayout(c);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(Ui.dp(15), 0, Ui.dp(13), 0);
        content.addView(pad.glyph, new LinearLayout.LayoutParams(Ui.dp(31), Ui.dp(31)));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(13), 0, Ui.dp(5), 0);
        texts.addView(pad.name);
        texts.addView(pad.value);
        content.addView(texts, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        if (label == R.string.sound && !Ui.isCompact() && Ui.textScale <= 1.05f) {
            LinearLayout.LayoutParams level = new LinearLayout.LayoutParams(Ui.dp(92), Ui.dp(20));
            level.rightMargin = Ui.dp(11);
            content.addView(meter, level);
        }
        // A label for the remote key, within the same focus stop as the on-screen action.
        if (label == R.string.control_center_2 && Ui.screenWdp >= 440 && Ui.textScale <= 1.15f) {
            TextView key = pad.tint(Ui.text(c, 10, Ui.semibold, Ui.IVORY), .92f);
            key.setText(R.string.menu);
            key.setGravity(Gravity.CENTER);
            key.setLetterSpacing(.035f);
            Ui.shrinkToWidth(key, 8.5f);
            GradientDrawable cap = new GradientDrawable();
            cap.setCornerRadius(Ui.dpf(6));
            cap.setColor(0x10888f99);
            cap.setStroke(Ui.hair(), 0xaf939aa7);
            key.setBackground(cap);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(Ui.dp(46), Ui.dp(21));
            slot.rightMargin = Ui.dp(8);
            content.addView(key, slot);
        }
        if (step) {
            ImageView prev = pad.tint(ControlCenter.icon(c, R.drawable.ic_chevron), .75f);
            prev.setRotation(180);
            content.addView(prev, new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15)));
        }
        content.addView(pad.tint(ControlCenter.icon(c, R.drawable.ic_chevron), .75f),
                new LinearLayout.LayoutParams(Ui.dp(15), Ui.dp(15)));
        if (label == R.string.sound) pad.fillListener = meter::focus;
        pad.addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        body.addView(pad, line(height));
        return pad;
    }

    static int widthDp() {
        return Math.min(Ui.clampW(WIDTH), Ui.screenWdp - Ui.insetLeft - Ui.insetRight - marginDp() * 2);
    }

    static int marginDp() {
        return Math.max(16, Math.min(36, Ui.screenWdp / 26));
    }

    FrameLayout.LayoutParams position() {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.dp(widthDp()), LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        p.setMarginEnd(Ui.dp(marginDp() + Ui.insetRight));
        return p;
    }

    // ---- opening -----------------------------------------------------------------------------

    private boolean showingNote;
    private static volatile Boolean cachedCanNightSound;
    private static final java.util.concurrent.ExecutorService NIGHT_IO =
            Compat.background("horizon-night", android.os.Process.THREAD_PRIORITY_BACKGROUND);

    void begin(boolean hasInputs) {
        boolean changed = inputs != hasInputs;
        inputs = hasInputs;
        touched = false;
        column = 1;
        skipApp = skipSays = null;
        onSkip = null;
        boolean hushes = Boolean.TRUE.equals(cachedCanNightSound);
        hush.setVisibility(hushes ? VISIBLE : GONE);
        mute.setVisibility(hushes ? GONE : VISIBLE);
        final Context appCtx = getContext().getApplicationContext();
        NIGHT_IO.execute(() -> {
            final boolean can = MediaTek.canNightSound(appCtx);
            final boolean on = can && MediaTek.nightSound(appCtx);
            cachedCanNightSound = can;
            post(() -> {
                hush.setVisibility(can ? VISIBLE : GONE);
                mute.setVisibility(can ? GONE : VISIBLE);
                if (can) paintHush(on);
            });
        });
        int accent = Horizon.accent();
        surface.invalidate();
        card.setBackground(pane(Ui.alpha(accent, .13f), 0x0bffffff));
        all.plainColor = Ui.alpha(accent, .18f);
        all.invalidate();
        if (changed) {
            device.glyph.setImageResource(inputs ? R.drawable.ic_hdmi : R.drawable.ic_night_view);
            AuraVista.badge(device.glyph, inputs ? 0xff2b8c85 : 0xffbb7746, 6, 10);
        }
        device.name.setText(inputs ? R.string.inputs_2 : R.string.night_glass);
        clockText.setTextColor(accent);
        ends.setTextColor(accent);
        mark.invalidate();
        bar.invalidate();
        for (Pad stop : new Pad[]{timer, sound, night, all, link, next, back, pause, forward}) stop.edgeLight = Ui.highContrast;
        removeCallbacks(restoreTitle);
        restoreTitle.run();
        show(null);
    }

    /** On screen: the connection is watched until {@link #unwatch}. */
    void watch() {
        watch.start(this::paintLink);
    }

    void unwatch() {
        removeCallbacks(checkSpeed);
        watch.stop();
        waitingSince = 0;
    }

    private void paintLink(Link.Now n) {
        net = n;
        boolean was = linkTray.getVisibility() == VISIBLE, on = n.is != Link.FINE;
        linkMark.setImageResource(n.wired ? R.drawable.ic_wired : R.drawable.ic_wifi);
        linkMark.setVisibility(!showingNote && !on && (n.wifi || n.wired) ? VISIBLE : GONE);
        if (on) {
            Context c = getContext();
            boolean film = this.film != null && this.film.mc != null, app = n.is == Link.APP || n.is == Link.BACK;
            String rate = n.mbps < .1f ? "" : "  ·  " + (n.mbps < 9.95f ? String.format(java.util.Locale.getDefault(), "%.1f", n.mbps)
                    : String.valueOf(Math.round(n.mbps))) + " Mbps";
            int name, icon = n.wired ? R.drawable.ic_wired : R.drawable.ic_wifi, color = 0xffc05f6c;
            String sub;
            switch (n.is) {
                case Link.NONE:
                    name = R.string.link_none;
                    sub = c.getString(R.string.link_none_sub);
                    break;
                case Link.OFFLINE:
                    name = R.string.link_offline;
                    sub = c.getString(n.wifi ? R.string.link_offline_wifi : R.string.link_offline_wired);
                    break;
                case Link.WEAK:
                case Link.SLOW:
                    name = n.is == Link.WEAK ? R.string.link_weak : R.string.link_slow;
                    sub = c.getString(R.string.link_waiting) + rate;
                    color = 0xffbb7746;
                    break;
                case Link.BACK:
                    name = R.string.link_back;
                    sub = c.getString(film && waits() ? R.string.link_back_film : R.string.connected);
                    color = 0xff2f877e;
                    break;
                default:
                    name = R.string.link_fine;
                    sub = c.getString(R.string.link_fine_app, film ? this.film.app : "");
                    color = 0xff4580d8;
            }
            say(link.name, c.getString(name));
            say(link.value, sub);
            link.glyph.setImageResource(app ? n.is == Link.BACK ? R.drawable.ic_check : R.drawable.ic_info : icon);
            AuraVista.badge(link.glyph, color, 6, 10);
            link.plainColor = Ui.alpha(color, .2f);
            link.invalidate();
        }
        if (was == on) return;
        boolean held = link.hasFocus() || next.hasFocus();
        linkTray.setVisibility(on ? VISIBLE : GONE);
        paintNext();
        if (held) (on ? link : first()).requestFocus();
    }

    /**
     * OK on the connection's row. True when it was for the player: the film is asked to go on from
     * where it stands. False when the network is what needs seeing to.
     */
    boolean retry() {
        if (net == null || net.is != Link.APP && net.is != Link.BACK) return false;
        // playing again by itself: a jump now would only stop it once more
        if (film == null || film.mc == null || !waits()) return true;
        // a second back, so the player has to fetch afresh and not only wait for what it asked for
        final long to = Math.max(0, film.standing() - 1000);
        final boolean seeks = film.can(Player.SEEK);
        film.send(t -> {
            if (seeks) t.seekTo(to);
            t.play();
        });
        note(getContext().getString(R.string.link_again));
        return true;
    }

    /** Not playing on, whether the app still tries or has given up and paused. */
    private boolean waits() {
        return !film.playing || film.waiting() > 0;
    }

    /** A film that waits is told to the connection's watch, which then says why. */
    private void watchWaiting() {
        long now = SystemClock.uptimeMillis(), waits = film != null ? film.waiting() : 0;
        if (waits == 0) waitingSince = 0;
        else if (waitingSince == 0) waitingSince = now;
        watch.film(film != null && film.playing && waits == 0,
                waits > 0 && Math.max(waits, now - waitingSince) >= STUCK_MS);
    }

    // ---- night sound ---------------------------------------------------------------------------

    /** Night sound has a button here, and Mute is OK on the sound's row. */
    boolean hushes() {
        return hush.getVisibility() == VISIBLE;
    }

    private boolean hushed;

    private void hush() {
        final boolean on = !hushed;
        paintHush(on);
        note(getContext().getString(on ? R.string.night_sound_on : R.string.night_sound_off));
        final Context app = getContext().getApplicationContext();
        new SafeThread(() -> MediaTek.nightSound(app, on), "night-sound").start();
    }

    private void paintHush(boolean on) {
        hushed = on;
        hush.plainColor = on ? 0x667f6ac4 : 0x10ffffff;
        hush.setContentDescription(getContext().getString(on ? R.string.night_sound_on : R.string.night_sound_off));
        hush.invalidate();
    }

    boolean showsInputs() {
        return inputs;
    }

    /** A button was pressed: nothing moves under the remote from now on. */
    void touched() {
        touched = true;
    }

    /** Where the focus starts: on Pause with something playing, else on the sleep timer. */
    Pad first() {
        return film != null ? pause : timer;
    }

    // ---- words -------------------------------------------------------------------------------

    void clock(long now, long end, long sleep, CharSequence time, CharSequence date, boolean draft) {
        timeline.bind(now, end, sleep, draft);
        fallback.setVisibility(timeline.getVisibility() == VISIBLE ? GONE : VISIBLE);
        clockText.setText(time.toString());
        fallback.setText(date);
    }

    void sleep(CharSequence text) {
        timer.value.setText(text);
    }

    void volume(CharSequence text, float level, boolean muted) {
        sound.value.setText(text);
        meter.level = Ui.clamp(level, 0f, 1f);
        meter.invalidate();
        mute.name.setText(muted ? R.string.quick_unmute : R.string.quick_mute);
        mute.glyph.setImageResource(muted ? R.drawable.ic_volume : R.drawable.ic_volume_off);
    }

    void device(CharSequence input, CharSequence preset) {
        night.value.setText(preset);
        CharSequence state = inputs ? input : preset;
        device.setContentDescription(state == null ? device.name.getText() : device.name.getText() + ", " + state);
    }

    /** A short message in the title's place, where there's no room on screen for one of its own. */
    void note(CharSequence text) {
        removeCallbacks(restoreTitle);
        showingNote = true;
        clockText.setVisibility(GONE);
        linkMark.setVisibility(GONE);
        title.setText(text);
        postDelayed(restoreTitle, 2600);
    }

    private final Runnable restoreTitle = new Runnable() {
        @Override
        public void run() {
            showingNote = false;
            title.setText(R.string.quick_controls_title);
            clockText.setVisibility(VISIBLE);
            if (net != null && net.is == Link.FINE && (net.wifi || net.wired)) linkMark.setVisibility(VISIBLE);
        }
    };

    // ---- what's playing ----------------------------------------------------------------------

    void film(MediaWatch.Playing p) {
        Player f = p == null || TextUtils.isEmpty(p.title) || Profiles.kids(getContext()) ? null : new Player(getContext(), p);
        // it opened with nothing playing and a button has been pressed since: the card waits for the next opening
        if (f != null && film == null && touched) return;
        if (f == null && film == null) return;
        show(f);
    }

    private void show(Player f) {
        boolean before = film != null, on = f != null;
        boolean same = before && on && TextUtils.equals(film.title, f.title) && TextUtils.equals(film.pkg, f.pkg);
        if (same) f.after(film);
        film = f;
        View focused = findFocus();
        if (!same) {
            removeCallbacks(sendAim);
            removeCallbacks(checkSpeed);
            aim = -1;
            following = null;
        }
        if (on) {
            cardApp.setText(f.song() && !TextUtils.isEmpty(f.by) ? f.by + "  ·  " + f.app : f.app);
            cardTitle.setText(f.title);
            boolean seeks = f.seeks();
            back.set(seeks ? R.drawable.ic_back10 : R.drawable.ic_prev, seeks ? R.string.quick_back : R.string.quick_previous);
            forward.set(seeks ? R.drawable.ic_forward10 : R.drawable.ic_next, seeks ? R.string.quick_forward : R.string.quick_next_song);
            back.setVisibility(seeks || f.can(Player.PREVIOUS) ? VISIBLE : INVISIBLE);
            forward.setVisibility(seeks || f.can(Player.NEXT) ? VISIBLE : INVISIBLE);
            paintPause(f.playing);
            if (!same) {
                wanted = f.playing ? f.rate() : 1f;
                NextUp.find(getContext(), f.episode, found -> {
                    if (film == null || !TextUtils.equals(film.title, f.title)) return;
                    following = found;
                    paintNext();
                });
            }
            paintSpeed();
        }
        paintNext();
        card.setVisibility(on ? VISIBLE : GONE);
        dateRow.setVisibility(on ? GONE : VISIBLE);
        boolean speeds = on && f.speeds();
        speed.setVisibility(speeds ? VISIBLE : GONE);
        device.setVisibility(speeds ? GONE : VISIBLE);
        boolean glass = !on && inputs;
        night.setVisibility(glass ? VISIBLE : GONE);
        nightLine.setVisibility(glass ? VISIBLE : GONE);
        if (focused != null && before != on && !touched) first().requestFocus();
        else if (focused instanceof Pad && !showing((Pad) focused)) {
            (focused == speed ? device : focused == device ? speed : first()).requestFocus();
        }
        removeCallbacks(second);
        if (on) second.run();
        else watchWaiting();
    }

    private boolean showing(Pad p) {
        for (Pad[] row : rows()) for (Pad q : row) if (q == p) return true;
        return false;
    }

    /** Once a second while the card is on screen and something plays: the time, and the bar under the title. */
    private final Runnable second = new Runnable() {
        @Override
        public void run() {
            removeCallbacks(this);
            if (film == null) return;
            paintTime();
            watchWaiting();
            if (film.playing && isAttachedToWindow() && isShown()) postDelayed(this, 1000);
        }
    };

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (second != null && visibility == VISIBLE && film != null) second.run();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        second.run();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(second);
        // a jump still waiting for one more press goes now, not never
        if (aim >= 0) {
            removeCallbacks(sendAim);
            if (aimSent != aim) sendAim.run();
        }
        super.onDetachedFromWindow();
    }

    /** Where it is now: where skipping has got to, until the player reports from there itself. */
    private long place() {
        if (aim >= 0 && SystemClock.uptimeMillis() - aimAt < 2500) return aim;
        aim = -1;
        return film.position();
    }

    private java.text.DateFormat endFmt;
    private boolean endFmt24;
    private java.util.Locale endFmtLocale;
    private String endFmtTz;
    private final Date endDate = new Date();
    private long endMin = Long.MIN_VALUE;
    private String endLabel = "";

    private String formatEnd(long at) {
        Context c = getContext();
        boolean h24 = DateFormat.is24HourFormat(c);
        java.util.Locale loc = java.util.Locale.getDefault();
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        String tzId = tz.getID();
        if (endFmt == null || endFmt24 != h24 || !loc.equals(endFmtLocale) || !tzId.equals(endFmtTz)) {
            endFmt = DateFormat.getTimeFormat(c);
            endFmt.setTimeZone(tz);
            endFmt24 = h24;
            endFmtLocale = loc;
            endFmtTz = tzId;
            endMin = Long.MIN_VALUE;
        }
        long min = (at + tz.getOffset(at)) / 60_000L;
        if (min != endMin) {
            endDate.setTime(at);
            endLabel = c.getString(R.string.quick_ends, endFmt.format(endDate));
            endMin = min;
        }
        return endLabel;
    }

    private void paintTime() {
        long pos = place();
        say(at, film.length > 0 || pos > 0 ? DateUtils.formatElapsedTime(Math.max(0, pos) / 1000) : "");
        bar.set(film.length > 0 ? Ui.clamp(pos / (float) film.length, 0f, 1f) : 0f);
        if (film.length <= 0) {
            say(ends, "");
        } else if (film.song() || !film.playing) {
            say(ends, DateUtils.formatElapsedTime(film.length / 1000));
        } else {
            long end = System.currentTimeMillis() + (long) ((film.length - pos) / Math.max(.25f, film.rate()));
            say(ends, formatEnd(end));
        }
    }

    /** Laid out again only when it says something new. */
    private static void say(TextView t, String s) {
        if (!TextUtils.equals(t.getText(), s)) t.setText(s);
    }

    private void paintPause(boolean playing) {
        pause.set(playing ? R.drawable.ic_pause : R.drawable.ic_play, playing ? R.string.quick_pause : R.string.quick_play);
    }

    private void playPause() {
        if (film == null || film.mc == null) return;
        boolean play = !film.playing;
        film.playing = play;
        paintPause(play);
        film.send(t -> {
            if (play) t.play();
            else t.pause();
        });
        second.run();
    }

    private void skip(int way) {
        if (film == null || film.mc == null) return;
        if (!film.seeks()) {
            film.send(t -> {
                if (way > 0) t.skipToNext();
                else t.skipToPrevious();
            });
            return;
        }
        if (!film.can(Player.SEEK)) {
            film.send(t -> {
                if (way > 0) t.fastForward();
                else t.rewind();
            });
            return;
        }
        long to = Math.max(0, place() + way * SKIP_MS);
        if (film.length > 0) to = Math.min(to, Math.max(0, film.length - 2000));
        aim = to;
        aimSent = -1;
        aimAt = SystemClock.uptimeMillis();
        paintTime();
        // several quick presses are one jump: a small TV's player empties its buffer at each
        removeCallbacks(sendAim);
        postDelayed(sendAim, 260);
    }

    private long aimSent = -1;
    private final Runnable sendAim = new Runnable() {
        @Override
        public void run() {
            if (film == null || aim < 0) return;
            final long to = aim;
            aimSent = to;
            aimAt = SystemClock.uptimeMillis();
            film.send(t -> t.seekTo(to));
        }
    };

    private void paintSpeed() {
        String s = wanted == Math.round(wanted) ? String.valueOf(Math.round(wanted)) : String.valueOf(wanted);
        speed.badgeText.setText(s + "×");
        speed.setContentDescription(speed.name.getText() + " " + s);
    }

    private void faster() {
        if (film == null || Build.VERSION.SDK_INT < 29) return;
        int i = 0;
        while (i < SPEEDS.length && SPEEDS[i] < wanted + .01f) i++;
        wanted = SPEEDS[i % SPEEDS.length];
        paintSpeed();
        final float to = wanted;
        film.send(t -> {
            if (Build.VERSION.SDK_INT >= 29) t.setPlaybackSpeed(to);
        });
        // some apps say they can and then don't: the button tells the truth a moment later
        removeCallbacks(checkSpeed);
        postDelayed(checkSpeed, 1600);
    }

    private final Runnable checkSpeed = new Runnable() {
        @Override
        public void run() {
            if (film == null || !film.playing) return;
            float is = film.rate();
            if (Math.abs(is - wanted) < .04f) return;
            wanted = is;
            paintSpeed();
            note(getContext().getString(R.string.quick_speed_kept));
        }
    };

    // ---- the next episode --------------------------------------------------------------------

    /**
     * Shown for an episode only: the next one by name where the guide knows it, and nothing at all
     * when the guide says there isn't one yet.
     */
    private void paintNext() {
        // the connection's row takes its place: there's no next episode without one
        boolean free = film != null && linkTray.getVisibility() != VISIBLE;
        boolean on = free && film.episode != null && (film.episode.number > 0 || following != null)
                && (film.can(Player.NEXT) || film.can(Player.SEEK) && film.length > 60_000 && (following == null || following.exists));
        boolean skip = free && skips();
        wayBack = free && !skip && !(on && ending()) ? JumpBack.place(film) : -1;
        if (skip || wayBack >= 0) {
            next.setVisibility(VISIBLE);
            nextArt.setVisibility(GONE);
            nextIcon.setImageResource(skip ? R.drawable.ic_next : R.drawable.ic_prev);
            nextName.setText(skip ? skipSays.isEmpty() ? getContext().getString(R.string.key_action_skip) : skipSays
                    : getContext().getString(R.string.quick_jump_back, DateUtils.formatElapsedTime(wayBack / 1000)));
            nextSub.setText(skip ? film.app : getContext().getString(R.string.quick_jump_back_sub));
            nextSub.setVisibility(VISIBLE);
            return;
        }
        nextName.setText(R.string.quick_next);
        nextIcon.setImageResource(R.drawable.ic_next);
        next.setVisibility(on ? VISIBLE : GONE);
        if (!on) return;
        boolean known = following != null && following.exists;
        StringBuilder b = new StringBuilder();
        if (known) {
            b.append('S').append(following.season).append(" E").append(following.number);
            if (!TextUtils.isEmpty(following.name)) b.append("  ·  ").append(following.name);
            if (following.minutes > 0) b.append("  ·  ").append(Words.minutes(following.minutes));
        } else if (!film.can(Player.NEXT)) {
            b.append(getContext().getString(R.string.quick_next_end));
        }
        nextSub.setText(b);
        nextSub.setVisibility(b.length() > 0 ? VISIBLE : GONE);
        Bitmap art = known ? following.art : null;
        nextArt.setImageBitmap(art);
        nextArt.setVisibility(art != null ? VISIBLE : GONE);
    }

    /** Someone who moved to the credits is after the next episode, not the way back. */
    private boolean ending() {
        return film.length - film.position() < 5 * 60_000L;
    }

    private boolean skips() {
        return skipSays != null && film != null && TextUtils.equals(skipApp, film.pkg);
    }

    /** The app shows a button of its own that skips, saying {@code says}; null when it's gone. */
    void offerSkip(String app, String says) {
        skipApp = app;
        skipSays = says;
        paintNext();
        if (next.getVisibility() != VISIBLE) {
            if (next.hasFocus()) first().requestFocus();
        } else if (skips() && !touched) next.requestFocus();
    }

    private void useNext() {
        if (film == null) return;
        if (skips()) {
            if (onSkip != null) onSkip.run();
            return;
        }
        if (wayBack < 0) {
            goNext();
            return;
        }
        // a second OK mustn't land on what this row says next
        pause.requestFocus();
        JumpBack.taken(SystemClock.elapsedRealtime());
        removeCallbacks(sendAim);
        aim = wayBack;
        sendAim.run();
        paintTime();
        paintNext();
    }

    private void goNext() {
        if (film == null || film.mc == null) return;
        if (film.can(Player.NEXT)) {
            film.send(MediaController.TransportControls::skipToNext);
            return;
        }
        // no such button in this app: from its last moments the app itself goes on to the next one
        removeCallbacks(sendAim);
        aim = Player.tail(film.pkg, film.length);
        sendAim.run();
        if (!film.playing) playPause();
        paintTime();
    }

    // ---- moving about ------------------------------------------------------------------------

    private List<Pad[]> rows() {
        List<Pad[]> out = new ArrayList<>();
        if (linkTray.getVisibility() == VISIBLE) out.add(new Pad[]{link});
        if (film != null) {
            List<Pad> keys = new ArrayList<>();
            for (Pad p : new Pad[]{back, pause, forward}) if (p.getVisibility() == VISIBLE) keys.add(p);
            out.add(keys.toArray(new Pad[0]));
            if (next.getVisibility() == VISIBLE) out.add(new Pad[]{next});
        }
        out.add(new Pad[]{hushes() ? hush : mute, off, speed.getVisibility() == VISIBLE ? speed : device});
        out.add(new Pad[]{timer});
        out.add(new Pad[]{sound});
        if (night.getVisibility() == VISIBLE) out.add(new Pad[]{night});
        out.add(new Pad[]{all});
        return out;
    }

    Pad focusedStop() {
        for (Pad[] row : rows()) for (Pad p : row) if (p.hasFocus()) return p;
        return all;
    }

    void move(View focused, int direction) {
        List<Pad[]> rows = rows();
        for (int i = 0; i < rows.size(); i++) {
            for (Pad p : rows.get(i)) {
                if (p != focused) continue;
                int to = i + direction;
                if (to < 0 || to >= rows.size()) return;
                Pad[] row = rows.get(to);
                row[row.length == 1 ? 0 : Math.min(column, row.length - 1)].requestFocus();
                return;
            }
        }
        first().requestFocus();
    }

    /** Left and Right between buttons that stand side by side. */
    void side(View focused, int direction) {
        for (Pad[] row : rows()) {
            for (int i = 0; i < row.length; i++) {
                if (row[i] != focused || row.length == 1) continue;
                column = Math.max(0, Math.min(row.length - 1, i + direction));
                row[column].requestFocus();
                return;
            }
        }
    }

    /** How far in: the accent's own light on a quiet line. */
    private static final class Bar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float far;

        Bar(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void set(float f) {
            // nothing is drawn again for less than half a pixel
            if (getWidth() > 0 && Math.abs(f - far) * getWidth() < .5f) return;
            far = f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = getHeight(), w = getWidth();
            p.setColor(0x29ffffff);
            c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
            if (far <= 0f) return;
            p.setColor(Horizon.accent());
            c.drawRoundRect(0, 0, Math.max(h, w * far), h, h / 2, h / 2, p);
        }
    }

    /** Actual system level. No extra audio polling or independently running animator. */
    private static final class Level extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float level, focused;

        Level(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void focus(float f) {
            focused = f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float pitch = getWidth() / 12f, mid = getHeight() / 2f;
            int hot = Ui.mix(Horizon.accent(), Pad.DARK, focused);
            int cold = Ui.mix(0x48ffffff, 0x4022354b, focused);
            for (int n = 0; n < 12; n++) {
                float r = pitch * .29f, x = pitch * (n + .5f), h = mid * (.38f + .05f * n);
                p.setColor(n < (level > 0 ? Math.max(1, Math.round(level * 12)) : 0) ? hot : cold);
                c.drawRoundRect(x - r, mid - h, x + r, mid + h, r, r, p);
            }
        }
    }
}

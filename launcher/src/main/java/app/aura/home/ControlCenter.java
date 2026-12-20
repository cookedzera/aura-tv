package app.aura.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import java.util.Locale;
import java.util.Set;

/**
 * Control Center: one slim pane at the right with Home still in sight beside it, and a four-action
 * panel for over a playing app, the pane one level deeper.
 */
final class ControlCenter {
    interface Host {
        Backdrop backdrop();

        /** Over another app: only the quick controls are built, and nothing is drawn or moved around them. */
        default boolean lean() {
            return false;
        }

        /** Takes the full board (or its Inputs) somewhere else than this panel; false to show it here. */
        default boolean expand(boolean inputs) {
            return false;
        }

        void hud(int icon, String text);

        void closeCc(boolean animate);

        /** The whole pane, rather than the four quick controls, is on show. */
        default void controlsExpanded(boolean full) { }

        void photoMode();

        /** The page of widgets to put on Home; false over another app, or where Home takes none. */
        default boolean canAddWidgets() {
            return false;
        }

        default void addWidgets() {
        }

        void open(Intent intent, View from);

        /** {@code then}, after the parents' PIN in a kids' profile. */
        void guarded(Runnable then);

        /** Recent apps, where apps holding memory are closed. */
        void recents();

        /** What's playing, large. */
        void nowPlaying();

        /** Turns the screen pitch black while keeping sound playing. */
        void quietScreen();

        /** Asks for a runtime permission when Control Center isn't hosted directly inside an Activity. */
        default void requestPermission(String permission, int code) { }

        /** Opens the phone companion organizer sheet / page. */
        default void openCompanion() { }

        /** Game mode was toggled on or off from Quick Actions. */
        default void gameModeChanged(boolean on) { }
    }

    /** How long Home takes to dim behind the pane. */
    static final long FROST_MS = 140;
    private static final int BLUE = 0xff3474da, VIOLET = 0xff7756ce;
    private static final int[] SLEEP_STEPS = {0, 15, 30, 60, 90, 120};

    final FrameLayout panel;
    private final Context ctx;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final boolean overlay;
    private volatile boolean released;
    /**
     * One thread for every reading (the toggles, the inputs, the day line, the notifications), just
     * below the screen's priority: four threads started together on each refresh competed with the
     * board's own frames on a four-core TV. One worker also lands results in the order they were asked.
     */
    private final java.util.concurrent.ExecutorService reader = Compat.background("cc", android.os.Process.THREAD_PRIORITY_DEFAULT + 4);
    /** Home, a little darker behind the pane. */
    private View veil;
    private LinearLayout header;
    private FrameLayout board;
    private SidePane.Scroller boardScroll;
    private GlassFrame.Way boardWay;
    private HorizonPanel quick;
    private GradientDrawable quickBg;
    private boolean expanded;
    private Pad returnStop;
    private boolean directInput;
    private int timerChoice;
    private boolean timerEdited, endChanged;
    private WifiSheet wifiSheet;
    private BtSheet btSheet;
    private final List<View> focusables = new ArrayList<>();

    /**
     * What's playing (null: nothing): a wide card with the cover takes Tonight's pick's place while
     * there's a song, and gives it back when the music stops. Focus on the card as it goes moves to Wi-Fi.
     */
    void music(MediaWatch.Playing p) {
        boolean timed = p != null && p.playing;
        String title = p == null ? null : p.title;
        // the compact panel needs the title and deadline only: no package icons or covers decoded over a video
        if (isOpen && !released && (timed != timedPlayback
                || timed && !android.text.TextUtils.equals(compactTitle, title))) {
            if (timerEdited && timerChoice < 0) endChanged = true;
            finishAt = 0;
            refreshSleep();
            if (timed) readHorizon();
            else horizonRead++;
        }
        compactTitle = title;
        timedPlayback = timed;
        nowOn = p;
        if (quick != null && isOpen && !expanded) quick.film(p);
        if (board == null) return;
        boolean on = p != null;
        if (on) {
            nowTitle.setText(p.title);
            // the app's name and icon from the same store as the notification rows: looked up once, not on every song
            Object[] f = p.pkg != null ? face(p.pkg) : null;
            nowBy.setText(p.by != null && !p.by.isEmpty() ? p.by : f != null && f[1] != null ? (String) f[0] : "");
            nowCard.setContentDescription(ctx.getString(p.playing ? R.string.now_playing : R.string.paused) + ", " + p.title + ", " + nowBy.getText());
            nowBar.set(p.progress);
            nowBar.setVisibility(p.progress > 0f ? View.VISIBLE : View.GONE);
            if (p.art != null) {
                if (p.art != nowShown) {
                    nowShown = p.art;
                    nowArt.setImageBitmap(p.art);
                }
            } else {
                nowShown = null;
                nowArt.setImageDrawable(f != null ? (Drawable) f[1] : null);
            }
        } else {
            nowShown = null;
            nowArt.setImageDrawable(null);
        }
        if (on == (nowCard.getVisibility() == View.VISIBLE)) return;
        if (!on && nowCard.hasFocus()) focusBoard();
        nowCard.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private long finishAt;
    private int horizonRead;
    private boolean timedPlayback;
    private final TextView time, date;
    /** The day in one quiet line at the foot: time in apps, and the weather where it's on. */
    private TextView info;
    /** The weather may be in that line. */
    private boolean dayWeather = true;
    /** The date in full, for the compact panel. */
    private String fullDate = "";
    private SidePane.Row vpnPill, sound, picture, boost, settings, actionsBtn, pick, widgetsBtn;
    /** In the list while Aura may not read the TV's notifications: OK lets it, where Aura can. */
    private SidePane.Row notesOff;
    private Pad nowCard, standby;
    private TextView nowTitle, nowBy;
    private ImageView nowArt;
    private HomeActivity.Meter nowBar;
    private Bitmap nowShown;
    /** The newest notification, just under the clock; the rest are a press away in {@link #notesSheet}. */
    private Pad noteCard;
    private final List<MediaWatch.Note> notesShown = new ArrayList<>();
    private NotesSheet notesSheet;
    private SidePane.Toggle wifi, bt;
    private TextView sleepCap;
    private Round sleep, screenOff, inputs, saverBtn;
    private final Slider volume;
    private SidePane.Bar night;
    /** The live source's name, as the last scan found it. */
    private CharSequence inputName = "";
    private InputSheet inputSheet;
    private QuickActionsSheet actionsSheet;
    private final List<InputSheet.Source> sources = new ArrayList<>();
    private final AudioManager audio;
    private SimpleDateFormat clockFmt;
    private boolean clockFmt24;
    private Locale clockFmtLocale;
    private String[] amPmStrings;
    /** The next pick, read in the background for the next time the pane opens. */
    private volatile Picks.Pick nextPick;
    private Picks.Pick shownPick;

    ControlCenter(Context a, Host h) {
        this(a, h.backdrop(), h);
    }

    ControlCenter(Context a, Backdrop backdrop, Host h) {
        ctx = a;
        host = h;
        overlay = backdrop == null;
        audio = Compat.svc(a, AudioManager.class);
        panel = HomeActivity.flat(a);
        panel.setClipChildren(false);
        panel.setContentDescription(a.getString(R.string.control_center_2));
        time = Ui.text(a, 23, Ui.bold, 0xFFFFFFFF);
        date = Ui.text(a, 13, Ui.regular, 0xB3FFFFFF);
        volume = new Slider(a);
        panel.setOnClickListener(v -> {
            if (isOpen && !back()) host.closeCc(true);
        });
        panel.setFocusable(false);
        panel.setVisibility(View.GONE);
        // Home keeps its prewarmed board. The short-lived over-video window
        // normally needs only the four quick controls.
        if (!h.lean()) buildBoard(a, backdrop);
    }

    private String compactTitle;
    private MediaWatch.Playing nowOn;
    /** This TV has inputs to switch to, as the last scan found: known to a panel that hasn't scanned. */
    private static volatile boolean inputsKnown;

    private void ensureBoard() {
        if (board != null) return;
        buildBoard(ctx, null);
        top(top);
        music(MediaWatch.now(ctx));
    }

    private void buildBoard(Context a, Backdrop backdrop) {
        // Home stays in sight beside the pane, a little darker; OK or a tap out there closes it
        veil = new View(a);
        veil.setBackgroundColor(overlay ? 0x59000000 : 0x73000000);
        panel.addView(veil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        GlassFrame pane = pane(new GlassFrame(a, backdrop, SidePane.RADIUS, SidePane.DARK) {
            /** Its fade goes straight onto each control's draws, never through an offscreen copy. */
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        });
        // the list ends at the pane's own edge; the corners are round enough to need no round clip
        pane.setClipToOutline(false);
        pane.setClickable(true);
        pane.setFocusable(false);
        board = pane;
        boardScroll = new SidePane.Scroller(a);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(Ui.dp(SidePane.PAD), Ui.dp(8), Ui.dp(SidePane.PAD), Ui.dp(10));
        boardScroll.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams scl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scl.topMargin = scl.bottomMargin = Ui.dp(7);
        board.addView(boardScroll, scl);
        panel.addView(board, SidePane.docked());
        boardWay = new GlassFrame.Way(board, SidePane.slideAt(board));

        // the time, the date, and the TV's own power
        header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(Ui.dp(4), 0, 0, 0);
        time.setIncludeFontPadding(false);
        time.setLetterSpacing(-0.04f);
        Ui.tabular(time);
        header.addView(time);
        date.setSingleLine(true);
        date.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dl.leftMargin = Ui.dp(10);
        dl.rightMargin = Ui.dp(8);
        header.addView(date, dl);
        standby = new Pad(a, null, 19, 0f);
        standby.plainColor = SidePane.TILE;
        standby.edgeLight = false;
        standby.focusScale = 1.1f;
        standby.setContentDescription(ctx.getString(R.string.standby));
        standby.addView(standby.tint(icon(a, R.drawable.ic_power), 1f), new FrameLayout.LayoutParams(Ui.dp(17), Ui.dp(17), Gravity.CENTER));
        header.addView(standby, new LinearLayout.LayoutParams(Ui.dp(38), Ui.dp(38)));
        col.addView(header, row(0, 42));

        // what's playing, small: the cover, the song, how far in
        nowCard = new Pad(a, null, 20, 0f);
        nowCard.plainColor = SidePane.TILE;
        nowCard.edgeLight = false;
        nowCard.focusScale = 1.03f;
        LinearLayout nr = new LinearLayout(a);
        nr.setGravity(Gravity.CENTER_VERTICAL);
        nr.setPadding(Ui.dp(9), 0, Ui.dp(14), 0);
        nowArt = new ImageView(a);
        nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        nowArt.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(11));
            }
        });
        nowArt.setClipToOutline(true);
        nr.addView(nowArt, new LinearLayout.LayoutParams(Ui.dp(40), Ui.dp(40)));
        LinearLayout nc = new LinearLayout(a);
        nc.setOrientation(LinearLayout.VERTICAL);
        nowTitle = nowCard.tint(Ui.text(a, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nc.addView(nowTitle, row(0, 0));
        nowBy = nowCard.tint(Ui.text(a, 11, Ui.regular, 0xFFFFFFFF), 0.7f);
        nowBy.setSingleLine(true);
        nowBy.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nc.addView(nowBy, row(1, 0));
        nowBar = new HomeActivity.Meter(a);
        nc.addView(nowBar, row(6, 3));
        LinearLayout.LayoutParams ncl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ncl.leftMargin = Ui.dp(11);
        nr.addView(nc, ncl);
        nowCard.addView(nr, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nowCard.onClick = host::nowPlaying;
        nowCard.setVisibility(View.GONE);
        col.addView(nowCard, row(8, NotesSheet.CARD_H));

        // the newest notification; OK shows them all in this same pane, holding OK dismisses this one
        noteCard = NotesSheet.card(a);
        noteCard.onClick = this::showNotesSheet;
        noteCard.onLongClick = () -> {
            if (!notesShown.isEmpty()) dismissNote(notesShown.get(0));
        };
        noteCard.setVisibility(View.GONE);
        col.addView(noteCard, row(8, NotesSheet.CARD_H));

        LinearLayout links = new LinearLayout(a);
        links.setClipChildren(false);
        wifi = new SidePane.Toggle(a, R.drawable.ic_wifi, ctx.getString(R.string.wi_fi));
        bt = new SidePane.Toggle(a, R.drawable.ic_bluetooth, ctx.getString(R.string.bluetooth));
        links.addView(wifi, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        btl.leftMargin = Ui.dp(10);
        links.addView(bt, btl);
        col.addView(links, row(8, 54));

        col.addView(volume, row(10, 46));
        night = new SidePane.Bar(a, 0xFFF2C083) {
            @Override
            void step(int by, boolean repeat) {
                stepNight(by);
            }

            @Override
            void press() {
                cycleNightGlass();
            }

            @Override
            void held() {
                turnNightGlassOff();
            }

            @Override
            void drag(float level) {
                setNight(Math.round(level * NightGlass.MAX_DIM / 5f) * 5);
            }
        };
        col.addView(night, row(8, 46));

        // four quick ones, round; a stick or box with no inputs has three
        LinearLayout quickRow = new LinearLayout(a);
        quickRow.setClipChildren(false);
        quickRow.setPadding(0, 0, 0, 0);
        sleep = new Round(a, R.drawable.ic_timer, VIOLET);
        screenOff = new Round(a, R.drawable.ic_screen_off, 0xff647085);
        inputs = new Round(a, R.drawable.ic_hdmi, BLUE);
        saverBtn = new Round(a, R.drawable.ic_photo, BLUE);
        sleepCap = under(quickRow, sleep, ctx.getString(R.string.sleep_timer));
        under(quickRow, screenOff, ctx.getString(R.string.screen_off));
        under(quickRow, inputs, ctx.getString(R.string.inputs_2));
        under(quickRow, saverBtn, ctx.getString(R.string.control_center_screensaver));
        // until the inputs have been read their place is kept empty, so nothing moves under the thumb
        inputs.setVisibility(View.INVISIBLE);
        col.addView(quickRow, row(10, 0));

        SidePane.Group more = new SidePane.Group(a);
        sound = listRow(more, R.string.sound, true);
        picture = listRow(more, R.string.picture, true);
        boost = listRow(more, R.string.key_action_switcher, true);
        actionsBtn = listRow(more, R.string.quick_actions, true);
        vpnPill = listRow(more, 0, true);
        vpnPill.label.setText("VPN");
        vpnPill.setVisibility(View.GONE);
        pick = listRow(more, R.string.tonights_pick, true);
        pick.setVisibility(View.GONE);
        notesOff = listRow(more, R.string.notifications_title, true);
        notesOff.value(ctx.getString(R.string.off));
        notesOff.setContentDescription(ctx.getString(R.string.cant_read_notifications_ok));
        notesOff.setVisibility(View.GONE);
        widgetsBtn = listRow(more, R.string.gallery_open, true);
        widgetsBtn.setVisibility(host.canAddWidgets() ? View.VISIBLE : View.GONE);
        settings = listRow(more, R.string.android_settings, true);
        col.addView(more, row(12, 0));
        info = Ui.text(a, 11, Ui.regular, 0x99FFFFFF);
        info.setGravity(Gravity.CENTER);
        info.setSingleLine(false);
        info.setMaxLines(2);
        info.setVisibility(View.GONE);
        col.addView(info, row(10, 0));

        wifiSheet = pane(new WifiSheet(a, backdrop, new WifiSheet.Host() {
            @Override
            public void hud(int icon, String text) {
                host.hud(icon, text);
            }

            @Override
            public void openSettings(Intent intent) {
                host.guarded(() -> launch(intent, wifi));
            }

            @Override
            public void requestNetwork(String ssid, String pass, Intent fallback) {
                host.guarded(() -> {
                    if (!WifiApproval.start(ctx, ssid, pass)) launch(fallback, wifi);
                });
            }

            @Override
            public void requestPermission(String permission, int code) {
                askPermission(permission, code);
            }

            @Override
            public void back() {
                ControlCenter.this.back();
            }
        }));
        btSheet = pane(new BtSheet(a, backdrop, new BtSheet.Host() {
            @Override
            public void hud(int icon, String text) {
                host.hud(icon, text);
            }

            @Override
            public void openSettings(Intent intent) {
                host.guarded(() -> launch(intent, bt));
            }

            @Override
            public void requestPermission(String permission, int code) {
                askPermission(permission, code);
            }

            @Override
            public void back() {
                ControlCenter.this.back();
            }
        }));
        inputSheet = pane(new InputSheet(a, backdrop, new InputSheet.Host() {
            @Override
            public void open(Intent intent, View from) {
                launch(intent, from);
            }

            @Override
            public void back() {
                ControlCenter.this.back();
            }
        }));
        notesSheet = pane(new NotesSheet(a, backdrop, new NotesSheet.Host() {
            @Override
            public void open(MediaWatch.Note note, View from) {
                openNote(note, from);
            }

            @Override
            public void dismiss(MediaWatch.Note note) {
                dismissNote(note);
            }

            @Override
            public void clear(List<MediaWatch.Note> notes) {
                clearNotes(notes);
            }

            @Override
            public Object[] face(String pkg) {
                return ControlCenter.this.face(pkg);
            }

            @Override
            public void back() {
                ControlCenter.this.back();
            }
        }));
        actionsSheet = pane(new QuickActionsSheet(a, backdrop, new QuickActionsSheet.Host() {
            @Override
            public void close() {
                hideQuickActions();
            }

            @Override
            public void hud(int icon, String text) {
                host.hud(icon, text);
            }

            @Override
            public void openInput(String inputId) {
                openInputById(inputId);
            }

            @Override
            public void gameModeChanged(boolean on) {
                refreshActionsBtn();
                host.gameModeChanged(on);
            }

            @Override
            public void nightGlassChanged() {
                refreshNightGlass();
            }

            @Override
            public void openCompanion() {
                host.closeCc(false);
                host.openCompanion();
            }
        }));
        for (View v : new View[]{wifiSheet, btSheet, inputSheet, notesSheet, actionsSheet}) v.setLayoutParams(SidePane.docked());

        focusables.addAll(Arrays.asList(standby, nowCard, noteCard, wifi, bt, volume, night, sleep, screenOff, inputs, saverBtn,
                sound, picture, boost, actionsBtn, vpnPill, pick, notesOff, widgetsBtn, settings));
        wifi.onClick = this::showWifi;
        bt.onClick = this::showBt;
        sleep.onClick = this::cycleSleep;
        sleep.onLongClick = host::quietScreen;
        // the screen dark, the sound on (as Standby's hold does): easier found as its own button
        screenOff.onClick = host::quietScreen;
        screenOff.onLongClick = this::toggleNightGlassQuick;
        inputs.onClick = this::showInputs;
        saverBtn.onClick = host::photoMode;
        picture.onClick = () -> host.guarded(() -> launch(new Intent("android.settings.DISPLAY_SETTINGS"), picture));
        sound.onClick = () -> openSound(sound);
        // what's holding memory is best seen, and closed, in recent apps
        boost.onClick = host::recents;
        actionsBtn.onClick = this::showQuickActions;
        widgetsBtn.onClick = host::addWidgets;
        vpnPill.onClick = () -> host.guarded(this::openVpn);
        vpnPill.onLongClick = () -> host.guarded(this::nextVpn);
        pick.onClick = this::watchTrailer;
        notesOff.onClick = () -> host.guarded(this::allowNotes);
        settings.onClick = () -> host.guarded(() -> launch(new Intent(Settings.ACTION_SETTINGS), settings));
        standby.onClick = this::standby;
        standby.onLongClick = host::quietScreen;
        refreshNightGlass();
    }

    /** Over another app there's no wallpaper to blur: the pane is one flat, nearly solid dark. */
    private <T extends GlassFrame> T pane(T g) {
        if (overlay) g.plainColor = Ui.GLASS_OVERLAY;
        return g;
    }

    private static LinearLayout.LayoutParams row(int topDp, int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                heightDp > 0 ? Ui.dp(heightDp) : ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(topDp);
        return p;
    }

    private SidePane.Row listRow(SidePane.Group in, int name, boolean leads) {
        SidePane.Row r = new SidePane.Row(ctx, name == 0 ? "" : ctx.getString(name), leads);
        in.addView(r, SidePane.Row.size());
        return r;
    }

    /** A round button with its name beneath it, an equal share of the row. */
    private TextView under(LinearLayout in, Round button, String name) {
        LinearLayout cell = new LinearLayout(ctx) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setClipChildren(false);
        // 46 dp circles in 54 dp views: the focus rim needs room inside the view's own bounds
        cell.addView(button, new LinearLayout.LayoutParams(Ui.dp(54), Ui.dp(54)));
        TextView cap = Ui.text(ctx, 11, Ui.medium, 0xD9FFFFFF);
        cap.setGravity(Gravity.CENTER);
        cap.setSingleLine(true);
        cap.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cap.setPadding(Ui.dp(2), 0, Ui.dp(2), 0);
        Ui.shrinkToWidth(cap, 8.5f);
        cell.addView(cap, row(1, 0));
        label(button, cap, name);
        in.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return cap;
    }

    // ---- layout helpers ----------------------------------------------------------------------

    private void askPermission(String permission, int code) {
        if (ctx instanceof Activity) {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                LivePanel.expectPermission((Activity) ctx);
                ((Activity) ctx).requestPermissions(WifiApproval.permissions(permission), code);
            }
        } else {
            host.requestPermission(permission, code);
        }
    }

    /** A 1x1 button module: glyph over a small label, lighting up white when focused. */
    /**
     * What the TV is sending to the screen: the output's resolution and refresh rate (the mode the
     * TV runs at, often 4K while the interface itself is drawn at 1080p), and the HDR the screen
     * says it takes. Android tells any app this; hardly any home screen shows it.
     */
    private String pictureLine() {
        try {
            WindowManager wm = Compat.svc(ctx, WindowManager.class);
            if (wm == null) wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return null;
            android.view.Display d = wm.getDefaultDisplay();
            int h, hz;
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                android.view.Display.Mode m = d.getMode();
                h = Math.min(m.getPhysicalWidth(), m.getPhysicalHeight());
                hz = Math.round(m.getRefreshRate());
            } else {
                android.graphics.Point pt = new android.graphics.Point();
                d.getRealSize(pt);
                h = Math.min(pt.x, pt.y);
                hz = Math.round(d.getRefreshRate());
            }
            String res = h >= 2100 ? "4K" : h >= 1400 ? "1440p" : h >= 1000 ? "1080p" : h >= 700 ? "720p" : h + "p";
            String hdr = "";
            if (android.os.Build.VERSION.SDK_INT >= 24 && d.getHdrCapabilities() != null) {
                java.util.Set<Integer> types = new java.util.HashSet<>();
                for (int t : d.getHdrCapabilities().getSupportedHdrTypes()) types.add(t);
                hdr = types.contains(android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) ? "Dolby Vision"
                        : types.contains(4) ? "HDR10+"
                        : types.contains(android.view.Display.HdrCapabilities.HDR_TYPE_HDR10) ? "HDR10"
                        : types.contains(android.view.Display.HdrCapabilities.HDR_TYPE_HLG) ? "HLG" : "";
            }
            // the HDR on a line of its own: two short lines read whole on the tile, one long one was cut
            return res + " · " + hz + " Hz" + (hdr.isEmpty() ? "" : "\n" + hdr);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Where the sound is going, and the best surround format it takes: a soundbar over HDMI (ARC or
     * eARC), Bluetooth, optical, or the TV's own speakers; Dolby Atmos, Dolby or DTS only when the
     * device lists it outright. Android 6 and later.
     */
    private String soundLine() {
        if (android.os.Build.VERSION.SDK_INT < 23 || audio == null) return null;
        try {
            android.media.AudioDeviceInfo best = null;
            int rank = -1;
            for (android.media.AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType(), r;
                if (t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) r = 6;
                else if (t == 29 /* HDMI eARC, Android 12 */ || t == android.media.AudioDeviceInfo.TYPE_HDMI_ARC) r = 5;
                else if (t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || t == android.media.AudioDeviceInfo.TYPE_USB_DEVICE) r = 4;
                else if (t == android.media.AudioDeviceInfo.TYPE_LINE_DIGITAL) r = 3;
                else if (t == android.media.AudioDeviceInfo.TYPE_HDMI) r = 2;
                else if (t == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) r = 1;
                else continue;
                if (r > rank) {
                    rank = r;
                    best = d;
                }
            }
            if (best == null) return null;
            int t = best.getType();
            String where = t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ? ctx.getString(R.string.bluetooth)
                    : t == 29 ? ctx.getString(R.string.soundbar_earc) : t == android.media.AudioDeviceInfo.TYPE_HDMI_ARC ? ctx.getString(R.string.soundbar_arc)
                    : t == android.media.AudioDeviceInfo.TYPE_LINE_DIGITAL ? ctx.getString(R.string.optical)
                    : t == android.media.AudioDeviceInfo.TYPE_HDMI ? "HDMI"
                    : t == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ? ctx.getString(R.string.tv_speakers) : ctx.getString(R.string.usb_audio);
            java.util.Set<Integer> enc = new java.util.HashSet<>();
            for (int e : best.getEncodings()) enc.add(e);
            String format = enc.contains(18 /* E-AC-3 JOC: Dolby Atmos */) ? "Atmos"
                    : enc.contains(14 /* Dolby TrueHD */) ? "TrueHD"
                    : enc.contains(android.media.AudioFormat.ENCODING_E_AC3) || enc.contains(android.media.AudioFormat.ENCODING_AC3) ? "Dolby"
                    : enc.contains(android.media.AudioFormat.ENCODING_DTS) ? "DTS" : "";
            return format.isEmpty() ? where : where + "\n" + format;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- VPN -------------------------------------------------------------------------------------

    private void refreshVpn() {
        List<String> apps = Vpn.apps(ctx);
        boolean on = Vpn.on(ctx);
        String mine = Vpn.chosen(ctx, apps);
        showVpn(apps.isEmpty(), on, mine != null ? Vpn.label(ctx, mine) : null);
    }

    private void showVpn(boolean noApps, boolean on, String name) {
        if (!on && noApps) {
            if (vpnPill.hasFocus()) focusBoard();
            vpnPill.setVisibility(View.GONE);
            return;
        }
        vpnPill.value(on ? ctx.getString(R.string.connected) + (name != null ? ", " + name : "") : name != null ? name : ctx.getString(R.string.off));
        vpnPill.setVisibility(View.VISIBLE);
    }

    /** Your VPN app, to switch it on or off there: Android lets no other app do it. */
    private void openVpn() {
        reader.execute(() -> {
            String mine = Vpn.chosen(ctx, Vpn.apps(ctx));
            final Intent i = mine != null ? Vpn.launch(ctx, mine) : null;
            main.post(() -> {
                if (released) return;
                if (i == null) launch(new Intent("android.net.vpn.SETTINGS"), vpnPill);
                else launch(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), vpnPill);
            });
        });
    }

    /** Several VPN apps: hold OK goes to the next. */
    private void nextVpn() {
        reader.execute(() -> {
            final List<String> apps = Vpn.apps(ctx);
            final String cur = Vpn.chosen(ctx, apps);
            final String next = apps.size() >= 2 ? apps.get((apps.indexOf(cur) + 1) % apps.size()) : null;
            if (next != null) Vpn.choose(ctx, next);
            final String label = next != null ? Vpn.label(ctx, next)
                    : !apps.isEmpty() ? Vpn.label(ctx, apps.get(0)) : "";
            main.post(() -> {
                if (released) return;
                if (apps.size() < 2) {
                    host.hud(R.drawable.ic_vpn, apps.isEmpty() ? ctx.getString(R.string.no_vpn_app_on_this) : ctx.getString(R.string.your_vpn_app_is, label));
                    return;
                }
                host.hud(R.drawable.ic_vpn, ctx.getString(R.string.vpn_app_name, label));
                refreshVpn();
            });
        });
    }

    // ---- notifications -------------------------------------------------------------------------

    /** Kept as a field so it can be let go: a static hook left pointing here would hold the whole home screen. */
    private final Runnable notesChanged = this::notesArrived;
    private static java.lang.ref.WeakReference<ControlCenter> notesOwner;
    private java.lang.ref.WeakReference<ControlCenter> prevNotesOwner;
    private Runnable prevNotes;
    private boolean notesAttached;
    private boolean volumeListening;
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (isOpen && !released) volume.sync();
        }
    };

    private final Runnable delayedNotes = this::refreshNotes;

    private static final String MTK_SOUND_PKG = "com.mediatek.tv.settings";
    private static final String MTK_SOUND_CLS = "com.mediatek.tv.settings.displayandsound.sound.SoundActivity";

    /** True when an external activity resolves, is exported and enabled, and needs no permission Aura lacks. */
    private static boolean canOpenActivity(Context c, Intent i) {
        if (c == null || i == null) return false;
        android.content.pm.ResolveInfo ri;
        try {
            int flags = i.getComponent() == null ? android.content.pm.PackageManager.MATCH_DEFAULT_ONLY : 0;
            ri = c.getPackageManager().resolveActivity(i, flags);
        } catch (RuntimeException e) {
            return false;
        }
        if (ri == null || ri.activityInfo == null || !ri.activityInfo.exported || !ri.activityInfo.enabled) return false;
        if (ri.activityInfo.applicationInfo != null && !ri.activityInfo.applicationInfo.enabled) return false;
        String perm = ri.activityInfo.permission;
        if (perm != null && !perm.isEmpty() && !Compat.granted(c, perm)) return false;
        String appPerm = ri.activityInfo.applicationInfo != null ? ri.activityInfo.applicationInfo.permission : null;
        return appPerm == null || appPerm.isEmpty() || Compat.granted(c, appPerm);
    }

    /** Picks MediaTek's sound side panel when open to Aura, else Sound settings, else Settings. */
    static Intent soundIntent(Context c) {
        Intent mtk = new Intent().setClassName(MTK_SOUND_PKG, MTK_SOUND_CLS);
        if (canOpenActivity(c, mtk)) return mtk;
        Intent sound = new Intent(Settings.ACTION_SOUND_SETTINGS);
        if (canOpenActivity(c, sound)) return sound;
        return new Intent(Settings.ACTION_SETTINGS);
    }

    private void openSound(View from) {
        host.guarded(() -> launch(soundIntent(ctx), from));
    }

    private void watchNotes(boolean on) {
        if (on == notesAttached) return;
        notesAttached = on;
        if (on) {
            prevNotes = MediaWatch.onNotes != notesChanged ? MediaWatch.onNotes : null;
            prevNotesOwner = notesOwner;
            notesOwner = new java.lang.ref.WeakReference<>(this);
            MediaWatch.onNotes = notesChanged;
        } else {
            ControlCenter prev = prevNotesOwner != null ? prevNotesOwner.get() : null;
            if (prevNotes != null && MediaWatch.onNotes == notesChanged && (prev == null || !prev.released)) {
                MediaWatch.onNotes = prevNotes;
                notesOwner = prevNotesOwner;
            } else {
                MediaWatch.clearNotes(notesChanged);
                if (notesOwner != null && notesOwner.get() == this) notesOwner = null;
            }
            prevNotes = null;
            prevNotesOwner = null;
        }
    }

    private void watchVolume(boolean on) {
        if (on == volumeListening) return;
        if (on) {
            IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (android.os.Build.VERSION.SDK_INT >= 23) f.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(volumeReceiver, f, Context.RECEIVER_NOT_EXPORTED);
                else ctx.registerReceiver(volumeReceiver, f);
                volumeListening = true;
            } catch (RuntimeException ignored) {
            }
        } else {
            volumeListening = false;
            try {
                ctx.unregisterReceiver(volumeReceiver);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /**
     * Only the notification rows are read again, a moment after the last change: a download's
     * progress ticking every second used to read the inputs, Wi-Fi, Bluetooth and memory with it.
     */
    private void notesArrived() {
        if (released || panel.getVisibility() != View.VISIBLE) return;
        panel.removeCallbacks(delayedNotes);
        panel.postDelayed(delayedNotes, 300);
    }

    /** The home screen or overlay is going: nothing static keeps pointing back at it. */
    void release() {
        released = true;
        isOpen = false;
        if (quick != null) quick.unwatch();
        pendingInputs = false;
        panel.removeCallbacks(delayedRefresh);
        panel.removeCallbacks(delayedWifi);
        panel.removeCallbacks(delayedBt);
        panel.removeCallbacks(delayedInputs);
        panel.removeCallbacks(delayedNotes);
        if (inputs != null) inputs.removeCallbacks(inputsRetry);
        main.removeCallbacksAndMessages(null);
        watchNotes(false);
        MediaWatch.clearNotes(notesChanged);
        watchVolume(false);
        reader.shutdown();
        if (board == null) return;
        // a sheet still open as home goes: its Wi-Fi, Bluetooth or Input listener goes with it
        if (wifiSheet.isOpen()) wifiSheet.close();
        wifiSheet.release();
        if (inputSheet.isOpen()) inputSheet.close();
        if (actionsSheet.isOpen()) actionsSheet.close();
        btSheet.release();
    }

    /** Apps' names and icons for the rows, looked up once: decoding an icon each refresh cost frames as the board opened. */
    private final java.util.Map<String, Object[]> appFaces = new java.util.concurrent.ConcurrentHashMap<>();

    private Object[] face(String pkg) {
        Object[] f = appFaces.get(pkg);
        if (f != null) return f;
        PackageManager pm = ctx.getPackageManager();
        try {
            f = new Object[]{String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))), pm.getApplicationIcon(pkg)};
        } catch (Exception e) {
            f = new Object[]{pkg, null};
        }
        if (appFaces.size() > 40) appFaces.clear();
        appFaces.put(pkg, f);
        return f;
    }

    private int notesGen;

    private void refreshNotes() {
        if (released || panel.getVisibility() != View.VISIBLE) return;
        final int gen = ++notesGen;
        reader.execute(() -> {
            final List<MediaWatch.Note> notes = MediaWatch.notes(ctx, Integer.MAX_VALUE);
            final java.util.Map<String, Object[]> faces = faces(notes);
            main.post(() -> {
                if (gen != notesGen || released || panel.getVisibility() != View.VISIBLE) return;
                keepFaces(faces);
                showNotes(notes);
            });
        });
    }

    /** Off the main thread: the name and icon of each app behind the notes given a row, not already known. */
    private java.util.Map<String, Object[]> faces(List<MediaWatch.Note> notes) {
        java.util.Map<String, Object[]> out = new java.util.HashMap<>();
        PackageManager pm = ctx.getPackageManager();
        for (MediaWatch.Note n : notes.subList(0, Math.min(notes.size(), NotesSheet.MOST))) {
            if (out.containsKey(n.pkg) || appFaces.containsKey(n.pkg)) continue;
            try {
                out.put(n.pkg, new Object[]{String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(n.pkg, 0))), pm.getApplicationIcon(n.pkg)});
            } catch (Exception e) {
                out.put(n.pkg, new Object[]{n.pkg, null});
            }
        }
        return out;
    }

    private void keepFaces(java.util.Map<String, Object[]> faces) {
        for (java.util.Map.Entry<String, Object[]> e : faces.entrySet()) if (!appFaces.containsKey(e.getKey())) appFaces.put(e.getKey(), e.getValue());
    }

    private void showNotes(List<MediaWatch.Note> list) {
        notesShown.clear();
        notesShown.addAll(list);
        boolean any = !list.isEmpty();
        if (any) {
            MediaWatch.Note newest = list.get(0);
            NotesSheet.bind(noteCard, newest, face(newest.pkg), System.currentTimeMillis(), list.size() - 1);
        }
        // the card comes and goes with the notifications: nothing new, nothing there
        if (!any && noteCard.hasFocus()) focusBoard();
        noteCard.setVisibility(any ? View.VISIBLE : View.GONE);
        // a kids' profile is never asked to set anything up, nor a TV whose debugging can't do it
        boolean ask = !MediaWatch.notesReadable() && !Profiles.kids(ctx) && Adb.on(ctx);
        if (!ask && notesOff.hasFocus()) focusBoard();
        notesOff.setVisibility(ask ? View.VISIBLE : View.GONE);
        if (notesSheet.isOpen()) {
            if (any) notesSheet.show(list);
            else hideNotesSheet();
        }
    }

    /** Aura approved to read the TV's notifications over the TV's own debugging link, as setup does it. */
    private void allowNotes() {
        final Context app = ctx.getApplicationContext();
        new SafeThread(() -> {
            // "cmd notification allow_listener" arrived in Android 8.1; before it the setting itself is written
            List<String> out = Adb.run(app, android.os.Build.VERSION.SDK_INT >= 27
                    ? "cmd notification allow_listener " + app.getPackageName() + "/" + MediaWatch.class.getName()
                    : MediaWatch.enableCommand(app));
            // once Android connects the listener, the rows refresh and this line goes by itself
            if (out != null && !out.get(0).contains("Exception") && !out.get(0).contains("Error")) return;
            main.post(() -> {
                if (!released) host.hud(R.drawable.ic_info, ctx.getString(out == null ? R.string.couldnt_reach_the_tvs_debugging : R.string.the_tv_didnt_allow_that));
            });
        }, "cc-notes-allow").start();
    }

    /** What the notification leads to, as the TV's own panel would open it. */
    private void openNote(MediaWatch.Note n, View from) {
        if (n.open != null) {
            try {
                host.closeCc(false);
                n.open.send();
                return;
            } catch (android.app.PendingIntent.CanceledException | RuntimeException ignored) {
                // the app took it back or refused it: open the app instead
            }
        }
        Intent i = Vpn.launch(ctx, n.pkg);
        if (i != null) launch(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), from);
    }

    private void dismissNote(MediaWatch.Note n) {
        if (!n.clearable) {
            host.hud(R.drawable.ic_info, ctx.getString(R.string.this_one_stays_until_its));
            return;
        }
        MediaWatch.dismiss(n.key);
        host.hud(R.drawable.ic_check, ctx.getString(R.string.dismissed));
    }

    private void clearNotes(List<MediaWatch.Note> notes) {
        for (MediaWatch.Note n : notes) if (n.clearable) MediaWatch.dismiss(n.key);
        host.hud(R.drawable.ic_check, ctx.getString(R.string.dismissed));
    }

    private void showNotesSheet() {
        if (!isOpen || notesShown.isEmpty()) return;
        attachSheet(notesSheet);
        onlySheet(notesSheet);
        boardAway();
        notesSheet.open(notesShown);
    }

    private void hideNotesSheet() {
        notesSheet.close();
        if (sheetOpen()) return;
        boardBack();
        if (!noteCard.isShown() || !noteCard.requestFocus()) focusBoard();
    }

    static ImageView icon(Context c, int res) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    /** The tvOS style: the board hangs from the top-right corner, as on Apple TV. */
    private boolean top;

    void top(boolean on) {
        // the pane hangs from the same corner in both styles; only Tonight's pick is the Aura style's own
        top = on;
        if (board != null) pick.setVisibility(!on && shownPick != null && Prefs.picks(ctx) ? View.VISIBLE : View.GONE);
    }

    // ---- open / close / keys -----------------------------------------------------------------

    private boolean isOpen, pendingInputs;
    private final Runnable delayedRefresh = this::refresh, delayedWifi = this::showWifi, delayedBt = this::showBt,
            delayedInputs = this::showInputs, inputsRetry = this::buildSegments;

    void open(boolean inputs) {
        // the full list is only laid out when it's asked for
        if (widgetsBtn != null) widgetsBtn.setVisibility(host.canAddWidgets() ? View.VISIBLE : View.GONE);
        openInternal(inputs, false);
    }

    private void openInternal(boolean inputs, boolean full) {
        if (inputs || full) ensureBoard();
        if (isOpen && board != null) onlySheet(null);
        isOpen = true;
        finishAt = 0;
        timerEdited = endChanged = false;
        returnStop = null;
        pendingInputs = false;
        panel.removeCallbacks(delayedRefresh);
        panel.removeCallbacks(delayedWifi);
        panel.removeCallbacks(delayedBt);
        panel.removeCallbacks(delayedInputs);
        panel.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        panel.animate().cancel();
        panel.setAlpha(1f);
        panel.setVisibility(View.VISIBLE);
        if (inputs || full) {
            showBoard(null);
            if (inputs) {
                if (hasInputs()) showInputs();
                else {
                    pendingInputs = true;
                    buildSegments();
                }
            }
        } else {
            if (quick != null && quick.textScale != Ui.textScale) {
                panel.removeView(quick);
                quick = null;
            }
            if (quick == null) {
                quick = new HorizonPanel(ctx);
                quick.timer.onClick = this::applyTimer;
                quick.sound.onClick = () -> {
                    if (quick.hushes()) volume.toggleMute();
                    else openSound(quick.sound);
                };
                quick.device.onClick = this::useDevice;
                quick.night.onClick = this::cycleNightGlass;
                quick.mute.onClick = volume::toggleMute;
                quick.off.onClick = host::quietScreen;
                quick.all.onClick = this::allControls;
                quick.link.onClick = () -> {
                    if (!quick.retry()) host.guarded(() -> host.open(new Intent(Settings.ACTION_WIFI_SETTINGS), quick.link));
                };
                panel.addView(quick, quick.position());
            }
            // Choose the third action once. A delayed HDMI scan may update its label, never its action.
            quick.begin(offersInputs());
            showQuick(quick.first());
            if (board != null && inputsSig == null) buildSegments();
        }
        panel.announceForAccessibility(panel.getContentDescription());
        tick(Calendar.getInstance());
        watchVolume(true);
        volume.sync();
        refreshNightGlass();
    }

    private void showQuick(Pad focus) {
        expanded = false;
        returnStop = null;
        pendingInputs = false;
        watchNotes(false);
        panel.removeCallbacks(delayedNotes);
        panel.removeCallbacks(delayedRefresh);
        panel.removeCallbacks(delayedInputs);
        if (board != null) {
            board.animate().cancel();
            veil.animate().cancel();
            board.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            board.setVisibility(View.GONE);
            veil.setVisibility(View.GONE);
        }
        // A translucent gradient across live video makes the compositor blend
        // every pixel. The compact panel supplies its own opaque backing.
        if (!host.lean()) {
            if (quickBg == null) {
                quickBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        new int[]{0x2505101f, 0xb305101f});
            }
            panel.setBackground(quickBg);
        }
        host.controlsExpanded(false);
        quick.animate().cancel();
        quick.setVisibility(View.VISIBLE);
        quick.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        quick.setTranslationX(Ui.calm() || overlay ? 0f : Ui.dpf(14));
        if (!Ui.calm() && !overlay) quick.animate().translationX(0).setDuration(150).setInterpolator(Ui.EASE_DECEL).start();
        focus.requestFocus();
        quick.watch();
        quick.film(nowOn);
        refreshSleep();
        refreshDevice();
    }

    void allControls() {
        if (quick != null) expandFrom(quick.all);
    }

    /** The whole board at once, as Menu in the quick controls over an app asks for. */
    void openFull() {
        openInternal(false, true);
    }

    void note(CharSequence text) {
        if (quick != null) quick.note(text);
    }

    /** Menu is a shortcut only in Quick controls. Preserve the originating row for Back. */
    boolean expandQuickControls() {
        return quick != null && expandFrom(quick.focusedStop());
    }

    private boolean expandFrom(Pad stop) {
        if (!isOpen || expanded || sheetOpen() || quick.getVisibility() != View.VISIBLE) return false;
        timerEdited = endChanged = false;
        if (host.expand(false)) return true;
        showBoard(stop);
        return true;
    }

    /** A shortcut to a sheet goes straight there. Only a visit from Horizon needs a return stop. */
    private void showBoard(Pad from) {
        ensureBoard();
        // A cached summary can belong to a different profile.
        // another profile's day, or the weather switched off since: gone before the next reading lands
        if (!Profiles.current(ctx).equals(dayProfile) || dayWeather && !Prefs.on(ctx, Prefs.WEATHER)) {
            info.setText("");
            info.setVisibility(View.GONE);
        }
        expanded = true;
        returnStop = from;
        directInput = false;
        if (quick != null) {
            quick.animate().cancel();
            quick.unwatch();
            quick.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            quick.setVisibility(View.GONE);
        }
        panel.setBackground(null);
        host.controlsExpanded(true);
        veil.setVisibility(View.VISIBLE);
        board.setVisibility(View.VISIBLE);
        board.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        boardScroll.scrollTo(0, 0);
        veil.animate().cancel();
        veil.setAlpha(Ui.calm() ? 1f : 0f);
        if (!Ui.calm()) {
            veil.animate().alpha(1f).setStartDelay(0).setDuration(FROST_MS).setInterpolator(Ui.SOFT).start();
            boardWay.jump(0f);
            boardWay.in(Ui.LOW_CC_OPEN, null);
        } else boardWay.jump(1f);
        wifi.requestFocus();
        watchNotes(true);
        showPick();
        refreshSleep();
        panel.removeCallbacks(delayedRefresh);
        panel.postDelayed(delayedRefresh, 220);
    }

    private void useDevice() {
        if (!quick.showsInputs()) {
            cycleNightGlass();
        } else if (offersInputs()) {
            if (host.expand(true)) return;
            showBoard(quick.device);
            directInput = true;
            if (hasInputs()) {
                showInputs();
            } else {
                pendingInputs = true;
                buildSegments();
            }
        } else {
            host.hud(R.drawable.ic_hdmi, ctx.getString(R.string.horizon_no_inputs));
        }
    }

    private void refreshDevice() {
        if (quick == null || !isOpen || expanded) return;
        String preset = nightPresetLabel(ctx, NightGlass.dim(ctx), NightGlass.warm(ctx));
        if (board == null) {
            quick.device(null, preset);
            return;
        }
        CharSequence input = hasInputs() ? inputName
                : ctx.getString(inputsSig == null && !inputsAsked ? R.string.checking : R.string.horizon_no_inputs);
        quick.device(input, preset);
    }

    void close(boolean animate, Runnable done) {
        isOpen = false;
        if (quick != null) quick.unwatch();
        pendingInputs = false;
        watchNotes(false);
        watchVolume(false);
        panel.removeCallbacks(delayedNotes);
        panel.removeCallbacks(delayedRefresh);
        panel.removeCallbacks(delayedWifi);
        panel.removeCallbacks(delayedBt);
        panel.removeCallbacks(delayedInputs);
        if (board != null) {
            inputs.removeCallbacks(inputsRetry);
            // the sheets go with the panel, and the next opening sets the board up again. The Inputs sheet
            // left open came back over the board next time, stale, with the focus underneath it
            if (wifiSheet.isOpen()) wifiSheet.close();
            if (btSheet.isOpen()) btSheet.close();
            if (inputSheet.isOpen()) inputSheet.close();
            if (notesSheet.isOpen()) notesSheet.close();
            if (actionsSheet.isOpen()) actionsSheet.close();
        }
        if (quick != null) quick.animate().cancel();
        // fading out, nothing in it takes the focus: the arrows on the home screen can't land on it
        panel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (host.lean() && !expanded) {
            panel.setVisibility(View.GONE);
            if (done != null) done.run();
            return;
        }
        if (animate && expanded && !Ui.calm()) boardWay.out(null);
        // a weak TV fades only the pane: the dimming over the whole screen goes at once
        if (board != null && Ui.light) veil.setAlpha(0f);
        panel.animate().alpha(0f).setStartDelay(0).setDuration(animate && !Ui.reduceMotion ? Ui.CLOSE : 0).setInterpolator(Ui.EASE_STANDARD)
                .withEndAction(() -> {
                    if (isOpen) return;
                    panel.setVisibility(View.GONE);
                    panel.setAlpha(1f);
                    if (done != null) done.run();
                }).start();
    }

    /** Attaches a sub-sheet to the window only when opened, keeping closed sheets out of Home's attached view tree. */
    private void attachSheet(View sheet) {
        if (sheet != null && sheet.getParent() == null) panel.addView(sheet, sheet.getLayoutParams());
    }

    /** The Wi-Fi sheet grows over the board out of its button; the board stops taking focus until it closes. */
    private void showWifi() {
        if (!isOpen) return;
        if (!wifiSheet.present()) {
            // a wired-only box: its own network settings, rather than a sheet with nothing to ask
            host.guarded(() -> launch(new android.content.Intent(android.provider.Settings.ACTION_SETTINGS), wifi));
            return;
        }
        attachSheet(wifiSheet);
        onlySheet(wifiSheet);
        boardAway();
        wifiSheet.open();
    }

    private void hideWifi() {
        wifiSheet.close();
        if (sheetOpen()) return;
        boardBack();
        refreshNetwork();
        wifi.requestFocus();
    }

    /**
     * A sheet is coming over the board: the board fades in the time of a close and takes no focus
     * from now on (it would otherwise until it's hidden), and the sheet grows out of the control
     * that opened it, its pivot on that control's centre (the board and the sheets share one place).
     */
    private void boardAway() {
        board.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        boardWay.jump(1f);
        board.animate().cancel();
        board.animate().alpha(0f).setStartDelay(0).setDuration(Ui.CLOSE)
                .setInterpolator(Ui.EASE_STANDARD).withEndAction(() -> {
                    if (sheetOpen()) board.setVisibility(View.INVISIBLE);
                }).start();
    }

    /** The board again as the last sheet goes, fading back in while the sheet fades out. */
    private void boardBack() {
        board.animate().cancel();
        board.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        board.setVisibility(View.VISIBLE);
        board.animate().alpha(1f).setStartDelay(0).setDuration(Ui.CLOSE).setInterpolator(Ui.EASE_DECEL).start();
    }

    /** Straight to the Wi-Fi sheet, once the board has settled. */
    void showWifiSoon() {
        panel.removeCallbacks(delayedWifi);
        panel.postDelayed(delayedWifi, 500);
    }

    /** Straight to the Bluetooth sheet, once the board has settled (the stack's low-battery card). */
    void showBluetoothSoon() {
        panel.removeCallbacks(delayedBt);
        panel.postDelayed(delayedBt, 500);
    }

    void syncVolume() {
        if (volume != null) volume.sync();
    }

    boolean isInputsOpen() {
        return inputSheet != null && inputSheet.isOpen();
    }

    boolean hasInputs() {
        return !sources.isEmpty();
    }

    /** Without a board nothing has been scanned here: what the last scan found elsewhere counts. */
    private boolean offersInputs() {
        return hasInputs() || board == null && inputsKnown;
    }

    private void showBt() {
        if (!isOpen) return;
        BluetoothAdapter ba = null;
        try {
            ba = BluetoothAdapter.getDefaultAdapter();
        } catch (RuntimeException ignored) {
        }
        if (ba == null) {
            // a box with no Bluetooth at all: Android's settings, not a sheet that can't switch anything on
            host.guarded(() -> launch(new android.content.Intent(android.provider.Settings.ACTION_SETTINGS), bt));
            return;
        }
        attachSheet(btSheet);
        onlySheet(btSheet);
        boardAway();
        btSheet.open();
    }

    private void hideBt() {
        btSheet.close();
        if (sheetOpen()) return;
        boardBack();
        refreshNetwork();
        bt.requestFocus();
    }

    boolean back() {
        if (board != null) {
            if (actionsSheet.isOpen()) {
                actionsSheet.back();
                return true;
            }
            if (notesSheet.isOpen()) {
                hideNotesSheet();
                return true;
            }
            if (inputSheet.isOpen()) {
                hideInputs();
                return true;
            }
            if (btSheet.isOpen()) {
                hideBt();
                return true;
            }
            if (wifiSheet.isOpen()) {
                if (!wifiSheet.back()) hideWifi();
                return true;
            }
        }
        if (returnStop != null) {
            showQuick(returnStop);
            return true;
        }
        if (!expanded && timerEdited) {
            timerEdited = false;
            refreshSleep();
            return true;
        }
        return false;
    }

    boolean handleKey(int code, View focused) {
        return handleKey(code, focused, false);
    }

    /** Four fixed stops on Horizon, geometry only on the full board. */
    boolean handleKey(int code, View focused, boolean repeat) {
        // inside a sheet the list scrolls and focuses itself; taking the key here sent focus to the
        // Wi-Fi button on the hidden board (requestFocus doesn't mind an invisible parent)
        if (sheetOpen()) return false;
        if (!expanded && quick != null) {
            quick.touched();
            if (!Pad.isArrow(code)) {
                // Keep the choice the viewer saw on key-down, even if a media callback lands before key-up.
                if (focused == quick.timer && Pad.isConfirm(code)) timerEdited = true;
                return false;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (timerEdited && code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    timerEdited = false;
                    refreshSleep();
                }
                quick.move(focused, code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
            } else {
                int step = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (focused == quick.timer && !repeat) stepTimer(step);
                else if (focused == quick.sound) volume.adjust(step, repeat);
                else if (focused != quick.timer) quick.side(focused, step);
            }
            return true;
        }
        int dir;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                dir = View.FOCUS_LEFT;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                dir = View.FOCUS_RIGHT;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                dir = View.FOCUS_UP;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                dir = View.FOCUS_DOWN;
                break;
            default:
                return false;
        }
        // a level is changed sideways, and left with Up or Down
        if (focused instanceof SidePane.Bar && (dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT)) return false;
        if (focused == null || !focusables.contains(focused)) {
            focusBoard();
            return true;
        }
        View next = Nav.next(focusables, focused, dir);
        if (next != null) next.requestFocus();
        return true;
    }

    // ---- live state --------------------------------------------------------------------------

    /** Each refresh's readings, so an older one arriving late doesn't paint over a newer one. */
    private int readGen;
    private String dayProfile;

    /** Location (for Wi-Fi scanning) was just allowed while the Wi-Fi sheet waited on it. */
    void wifiResult(int result, Intent data) {
        if (!wifiSheet.isOpen()) return;
        if (WifiApproval.saved(result, data)) host.hud(R.drawable.ic_wifi, ctx.getString(R.string.saved));
        else if (result == Activity.RESULT_OK) wifiSheet.openWifiSettings();
        wifiGranted();
    }

    void wifiGranted() {
        if (wifiSheet.isOpen()) wifiSheet.granted();
    }

    /** Bluetooth connect was just allowed while the Bluetooth sheet waited on it. */
    void btGranted() {
        if (btSheet.isOpen()) btSheet.granted();
    }

    void refresh() {
        volume.sync();
        refreshSleep();
        refreshNightGlass();
        if (board == null) return;
        // the rest are calls into Android (the picture and sound, VPN apps, notifications and their
        // apps, Wi-Fi, Bluetooth, memory): read off the main thread, then shown. Just after a restart
        // Android answers them slowly, and on the main thread they held the remote for seconds.
        // The board's own readings go first; the inputs, the slowest to answer, last
        final int gen = ++readGen;
        reader.execute(() -> {
            final String pic = pictureLine(), snd = soundLine();
            List<String> apps = Vpn.apps(ctx);
            final boolean vpnOn = Vpn.on(ctx), noVpnApps = apps.isEmpty();
            String mine = Vpn.chosen(ctx, apps);
            final String vpnName = mine != null ? Vpn.label(ctx, mine) : null;
            final List<MediaWatch.Note> notes = MediaWatch.notes(ctx, Integer.MAX_VALUE);
            final java.util.Map<String, Object[]> faces = faces(notes);
            final Object[] net = readNetwork();
            final ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ActivityManager am = Compat.svc(ctx, ActivityManager.class);
            if (am != null) am.getMemoryInfo(mi);
            main.post(() -> {
                if (gen != readGen || released) return;
                // what the picture and the sound are doing now, on their rows
                sound.value(snd == null ? "" : snd.replace("\n", ", "));
                picture.value(pic == null ? "" : pic.replace(" · ", ", ").replace("\n", ", "));
                showVpn(noVpnApps, vpnOn, vpnName);
                keepFaces(faces);
                showNotes(notes);
                showNetwork(net);
                showMemory(mi);
            });
        });
        refreshDay();
        buildSegments();
    }

    /** Off the main thread: {@code {online, on Wi-Fi, on cellular, Wi-Fi SSID, Bluetooth on, Bluetooth's caption}}. */
    private Object[] readNetwork() {
        ConnectivityManager cm = Compat.svc(ctx, ConnectivityManager.class);
        boolean online = Compat.hasNetwork(cm);
        // a wired box or cellular tablet is online without Wi-Fi: the button lights, its caption says which
        boolean onWifi = online && Compat.onWifi(cm, false);
        boolean onCell = online && !onWifi && Compat.onCellular(cm);
        String wifiSsid = onWifi ? wifiSheet.connectedSsid() : null;
        boolean btOn = false;
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            btOn = ba != null && ba.isEnabled();
        } catch (RuntimeException ignored) {
        }
        String btName = btOn ? btSheet.connectedName() : ctx.getString(R.string.bluetooth_off);
        return new Object[]{online, onWifi, onCell, wifiSsid, btOn, btName};
    }

    private void showNetwork(Object[] net) {
        boolean online = (Boolean) net[0], onWifi = (Boolean) net[1], onCell = (Boolean) net[2];
        String wifiSsid = (String) net[3];
        boolean btOn = (Boolean) net[4];
        // a wired box or cellular tablet is online without Wi-Fi: the button says which it is
        boolean wired = online && !onWifi && !onCell;
        wifi.show(wired ? R.drawable.ic_wired : onCell ? R.drawable.ic_cellular : R.drawable.ic_wifi,
                ctx.getString(wired ? R.string.ethernet : onCell ? R.string.cellular : R.string.wi_fi),
                !online ? ctx.getString(R.string.offline) : onWifi && wifiSsid != null && !wifiSsid.isEmpty() ? wifiSsid
                        : ctx.getString(R.string.connected), online);
        bt.show(R.drawable.ic_bluetooth, ctx.getString(R.string.bluetooth), !btOn ? ctx.getString(R.string.off)
                : ctx.getString(R.string.bluetooth).equals(net[5]) ? ctx.getString(R.string.on) : (String) net[5], btOn);
    }

    /**
     * After the Wi-Fi or Bluetooth sheet: only what it could have changed is read again, not the
     * inputs, the day and every notification with it. No generation to check: the one reader lands
     * results in the order they were asked, so this is never older than what's on show.
     */
    private void refreshNetwork() {
        reader.execute(() -> {
            final Object[] net = readNetwork();
            main.post(() -> {
                if (!released) showNetwork(net);
            });
        });
    }

    void tick(Calendar now) {
        boolean h24 = DateFormat.is24HourFormat(ctx);
        Locale loc = Locale.getDefault();
        if (clockFmt == null || clockFmt24 != h24 || !loc.equals(clockFmtLocale)) {
            clockFmt24 = h24;
            clockFmtLocale = loc;
            clockFmt = new SimpleDateFormat(h24 ? "H:mm" : "h:mm", loc);
            amPmStrings = new java.text.DateFormatSymbols(loc).getAmPmStrings();
        }
        clockFmt.setTimeZone(now.getTimeZone());
        String t = clockFmt.format(now.getTime());
        if (h24) {
            time.setText(t);
        } else {
            android.text.SpannableString clock = new android.text.SpannableString(t + " " + amPmStrings[now.get(Calendar.AM_PM)]);
            clock.setSpan(new android.text.style.RelativeSizeSpan(.54f),
                    t.length(), clock.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            time.setText(clock);
        }
        fullDate = Words.date("EEEE, d MMMM", now.getTimeInMillis());
        date.setText(Words.date("EEE d MMM", now.getTimeInMillis()));
        refreshSleep();
        if (isOpen && !released) readHorizon();
    }

    private void readHorizon() {
        final int generation = ++horizonRead;
        reader.execute(() -> {
            long now = System.currentTimeMillis();
            long remaining = Profiles.kids(ctx) ? -1 : MediaWatch.remainingMs(ctx);
            main.post(() -> {
                if (generation != horizonRead || !isOpen || released || Profiles.kids(ctx) && remaining > 0) return;
                finishAt = remaining > 0 && remaining <= 86400000L ? now + remaining : 0;
                refreshSleep();
            });
        });
    }

    private void refreshTimeline(long left) {
        if (!isOpen || expanded || quick == null) return;
        long now = System.currentTimeMillis();
        // A hollow marker is a proposal only. Back and moving down restore the actual deadline.
        boolean preview = timerEdited && timerChoice > 0;
        long sleepAt = preview ? now + SLEEP_STEPS[timerChoice] * 60000L : left > 0 ? now + left : 0;
        quick.clock(now, finishAt, sleepAt, time.getText(), fullDate, preview);
    }

    private void refreshSleep() {
        long left = Power.sleepLeftMs(ctx);
        refreshTimeline(left);
        if (quick != null && isOpen && !expanded) {
            if (!timerEdited) {
                timerChoice = left > 0 ? 0 : canOfferEnd() ? -1 : 1;
                endChanged = false;
            }
            showTimerChoice(left);
        }
        if (board == null) return;
        sleep.setOn(left > 0);
        label(sleep, sleepCap, left <= 0 ? ctx.getString(R.string.sleep_timer) : ctx.getString(Power.atEnd(ctx) ? R.string.at_the_end_value : R.string.sleep_in_value, duration((int) Math.ceil(left / 60_000.0))));
    }

    private void showTimerChoice(long left) {
        quick.sleep(timerChoice < 0 ? ctx.getString(R.string.horizon_at_end)
                : timerChoice == 0 ? ctx.getString(R.string.horizon_cancel, duration((int) Math.ceil(left / 60_000.0)))
                : ctx.getString(R.string.quick_timer_start, duration(SLEEP_STEPS[timerChoice])));
    }

    private boolean canOfferEnd() {
        long remaining = finishAt - System.currentTimeMillis();
        return remaining >= 120_000L && remaining <= 6 * 3_600_000L && !Profiles.kids(ctx);
    }

    private void stepTimer(int step) {
        long left = Power.sleepLeftMs(ctx);
        int first = left > 0 ? 0 : 1;
        boolean end = canOfferEnd();
        int count = SLEEP_STEPS.length - first + (end ? 1 : 0);
        int index = timerChoice < 0 ? count - 1 : timerChoice - first;
        int next = first + Compat.mod(index + step, count);
        timerChoice = next == SLEEP_STEPS.length ? -1 : next;
        timerEdited = true;
        endChanged = false;
        showTimerChoice(left);
        refreshTimeline(left);
    }

    private void applyTimer() {
        timerEdited = false;
        if (timerChoice == 0) {
            Power.setSleep(ctx, 0);
            host.hud(R.drawable.ic_moon, ctx.getString(R.string.sleep_timer_off));
        } else if (!Power.canSleep(ctx)) {
            host.hud(R.drawable.ic_info, ctx.getString(R.string.the_sleep_timer_needs_setup));
        } else if (timerChoice < 0) {
            // A lost or changed playback estimate must not silently arm a fixed timer.
            if (!endChanged && canOfferEnd() && Power.setSleepAtEnd(ctx)) {
                Power.offerWarnings(ctx);
                host.hud(R.drawable.ic_moon, ctx.getString(R.string.tv_sleeps_when_this_ends,
                        duration((int) Math.ceil(Power.sleepLeftMs(ctx) / 60_000.0))));
            } else {
                finishAt = 0;
                host.hud(R.drawable.ic_info, ctx.getString(R.string.horizon_end_lost));
            }
        } else {
            int minutes = SLEEP_STEPS[timerChoice];
            Power.setSleep(ctx, minutes);
            Power.offerWarnings(ctx);
            host.hud(R.drawable.ic_moon, ctx.getString(R.string.tv_will_fade_out_and_sleep, duration(minutes)));
        }
        refreshSleep();
    }

    /** A round button's caption, which is also what TalkBack says for the button. */
    private static void label(Round r, TextView cap, String s) {
        cap.setText(s);
        r.setContentDescription(s);
    }

    private void showMemory(ActivityManager.MemoryInfo mi) {
        boost.value(mi.totalMem > 0 ? ctx.getString(R.string.mb_free, mi.availMem / (1024 * 1024)) : "");
    }

    private String availableStorage() {
        try {
            long bytes = new android.os.StatFs(ctx.getFilesDir().getPath()).getAvailableBytes();
            return android.text.format.Formatter.formatShortFileSize(ctx, bytes);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Local time in apps, free storage and weather, read off the UI thread. */
    private void refreshDay() {
        final int generation = readGen;
        final String profile = Profiles.current(ctx);
        reader.execute(() -> {
            long today = Habits.todayMs(ctx);
            // Usage access is optional. Keep the same footprint with a useful local reading;
            // with neither, say so, not a bare dash
            String storage = today < 0 ? availableStorage() : null;
            final String day = today >= 0 ? compact(today) : storage != null ? storage : ctx.getString(R.string.off);
            Weather.Now wx = Weather.visible(ctx);
            final String line = wx == null ? "" : wx.city.isEmpty()
                    ? ctx.getString(R.string.outside_weather, wx.temp, Words.inSentence(wx.condition()))
                    : ctx.getString(R.string.outside_weather_in, wx.temp, Words.inSentence(wx.condition()), wx.city);
            preparePick();
            main.post(() -> {
                if (released || generation != readGen || !profile.equals(Profiles.current(ctx))
                        || wx != null && !Prefs.on(ctx, Prefs.WEATHER)) return;
                dayProfile = profile;
                dayWeather = wx != null;
                if (shownPick == null) showPick(); // first time: no need to wait for the next opening
                String used = today >= 0 ? day + " " + ctx.getString(R.string.in_apps_today)
                        : storage != null ? ctx.getString(R.string.storage_available) + " " + day : "";
                String foot = used.isEmpty() || line.isEmpty() ? used + line : used + "  ·  " + line;
                info.setText(foot);
                info.setVisibility(foot.isEmpty() ? View.GONE : View.VISIBLE);
            });
        });
    }

    /** Off the main thread: the next pick in the pool and its poster, ready for the next opening. */
    private void preparePick() {
        if (nextPick != null || !Prefs.picks(ctx)) return;
        List<Picks.Pick> all = Picks.load(ctx);
        if (all.isEmpty()) return;
        android.content.SharedPreferences prefs = ctx.getSharedPreferences("aura", Context.MODE_PRIVATE);
        int at = prefs.getInt("pick_at", 0);
        nextPick = all.get(Compat.mod(at, all.size()));
        prefs.edit().putInt("pick_at", at + 1).apply();
    }

    /** A different show each time the board opens. */
    private void showPick() {
        if (!Prefs.picks(ctx)) {
            pick.setVisibility(View.GONE);
            return;
        }
        Picks.Pick p = nextPick;
        if (p == null) return;
        nextPick = null;
        shownPick = p;
        pick.value(p.name);
        pick.setVisibility(top ? View.GONE : View.VISIBLE);
    }

    /** Its trailer on YouTube, or the TV's own search when YouTube isn't installed. */
    private void watchTrailer() {
        if (shownPick == null) return;
        launch(Picks.watch(ctx, shownPick), pick);
    }

    /** The pool was made again for a new taste (or switched off): the next opening shows a pick from it. */
    void picksChanged() {
        nextPick = null;
        shownPick = null;
        if (board != null) pick.setVisibility(View.GONE);
    }

    private static String compact(long ms) {
        long min = ms / 60_000;
        return min < 60 ? min + "m" : (min / 60) + "h " + (min % 60) + "m";
    }

    /**
     * The TV's inputs, read off the main thread: asking the input service for each input's state
     * and name (and the CEC service for the box behind it) held the remote for a second or more on
     * a slow TV, every time Control Center opened or a notification came in. What was found is
     * applied on the main thread, and only when an input, its state or its name actually changed.
     */
    private void buildSegments() {
        final int gen = ++inputsGen;
        reader.execute(() -> {
            final Object[] found;
            try {
                found = readInputs();
            } catch (RuntimeException e) {
                // the TV's input service not answering: Control Center opens without the input buttons
                // (a stick without one, like a Fire TV Stick, simply has none: nothing to report)
                if (!Compat.noTvInputs(ctx)) Trouble.caught("Control Center inputs", e);
                // never read once: no inputs to offer, rather than a place kept empty
                main.post(() -> {
                    if (gen != inputsGen || released || inputsSig != null) return;
                    applyInputs(null);
                });
                return;
            }
            main.post(() -> {
                if (gen != inputsGen || released) return;
                applyInputs(found);
            });
        });
    }

    /** Off the main thread: {@code {signature, sources, lead}}, or null for a TV with no input service. */
    private Object[] readInputs() {
        if (Compat.noTvInputs(ctx)) return null;
        TvInputManager tim;
        List<TvInputInfo> raw;
        try {
            tim = (TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
            if (tim == null) return null;
            raw = tim.getTvInputList();
        } catch (RuntimeException e) {
            return null;
        }
        if (raw == null) return null;
        List<TvInputInfo> list = new ArrayList<>();
        for (TvInputInfo info : raw) {
            if (info == null) continue;
            try {
                // hiding an input in the TV's settings arrived in Android 7
                if (android.os.Build.VERSION.SDK_INT >= 24 && info.isHidden(ctx)) continue;
                // one the parents hid from a kids' profile isn't offered here either, as on its home screen
                if (!HomeKeys.allowed(ctx, "input:" + info.getId())) continue;
                if (info.isPassthroughInput() || builtInTuner(info)) list.add(info);
            } catch (RuntimeException ignored) {
            }
        }
        // each input's port and name once: they were looked up again for the sort, the signature and the row
        final java.util.Map<String, String> ports = new java.util.HashMap<>(), labels = new java.util.HashMap<>();
        final java.util.Map<String, Integer> states = new java.util.HashMap<>();
        for (TvInputInfo info : list) {
            String id = info.getId();
            String port = port(info);
            ports.put(id, port);
            labels.put(id, label(info, port));
            int st = TvInputManager.INPUT_STATE_DISCONNECTED;
            try {
                st = tim.getInputState(id);
            } catch (RuntimeException ignored) {
            }
            states.put(id, st);
        }
        // HDMI first, in the order of the ports (a device stays where you remember it), then the
        // TV's own tuners (antenna, cable, satellite), then the rest
        java.util.Collections.sort(list, (x, y) -> {
            int tx = order(x), ty = order(y);
            return tx != ty ? tx - ty : ports.get(x.getId()).compareTo(ports.get(y.getId()));
        });
        StringBuilder sig = new StringBuilder();
        for (TvInputInfo info : list) sig.append(info.getId()).append('=').append(states.get(info.getId())).append(':').append(labels.get(info.getId())).append('|');
        List<InputSheet.Source> out = new ArrayList<>();
        InputSheet.Source lead = null;
        for (TvInputInfo info : list) {
            int state = states.get(info.getId());
            boolean tuner = !info.isPassthroughInput(), hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
            boolean live = !tuner && state == TvInputManager.INPUT_STATE_CONNECTED;
            boolean standby = !tuner && state == TvInputManager.INPUT_STATE_CONNECTED_STANDBY;
            String what = tuner ? ctx.getString(R.string.input_channels)
                    : live ? ctx.getString(R.string.input_live)
                    : standby ? ctx.getString(R.string.input_standby)
                    : ctx.getString(R.string.input_nothing);
            Intent open = tuner ? tunerIntent(info) : passthroughIntent(ctx, info.getId());
            String name = labels.get(info.getId()), port = ports.get(info.getId());
            int kind = InputSheet.kindOf(name, hdmi ? Cec.type(ctx, port) : Cec.UNKNOWN, hdmi, tuner);
            InputSheet.Source src = new InputSheet.Source(info.getId(), name, port, what, kind, live, standby, open);
            out.add(src);
            if (lead == null && live) lead = src;
        }
        if (lead == null && !out.isEmpty()) lead = out.get(0);
        return new Object[]{sig.toString(), out, lead};
    }

    /** Passthrough HDMI/AV input intent with explicit channel item MIME type and safe untyped fallback. */
    static Intent passthroughIntent(Context c, String id) {
        android.net.Uri uri = TvContract.buildChannelUriForPassthroughInput(id);
        Intent typed = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, TvContract.Channels.CONTENT_ITEM_TYPE);
        return Compat.resolvesAllowed(c, typed) ? typed : new Intent(Intent.ACTION_VIEW, uri);
    }

    /** Resolves an input id, port name ("HDMI 2") or friendly label to an allowed TV input Intent. */
    static Intent resolveInputIntent(Context c, String target) {
        if (c == null || target == null || target.isEmpty()) return null;
        if (!Compat.noTvInputs(c)) {
            try {
                TvInputManager tim = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
                List<TvInputInfo> raw = tim != null ? tim.getTvInputList() : null;
                if (raw != null) {
                    for (TvInputInfo info : raw) {
                        if (info == null) continue;
                        String id = info.getId();
                        if (id == null) continue;
                        if (android.os.Build.VERSION.SDK_INT >= 24 && info.isHidden(c)) continue;
                        if (!HomeKeys.allowed(c, "input:" + id)) continue;
                        CharSequence lbl = info.loadLabel(c);
                        String name = lbl != null ? lbl.toString() : "";
                        boolean match = target.equals(id) || target.equalsIgnoreCase(name);
                        if (!match && android.os.Build.VERSION.SDK_INT >= 24) {
                            CharSequence custom = info.loadCustomLabel(c);
                            if (custom != null && target.equalsIgnoreCase(custom.toString())) match = true;
                        }
                        if (!match && info.getType() == TvInputInfo.TYPE_HDMI && target.toLowerCase(Locale.ROOT).startsWith("hdmi")) {
                            String digits = target.replaceAll("[^0-9]", "");
                            String idDigits = id.replaceAll("[^0-9]", "");
                            if (!digits.isEmpty() && idDigits.endsWith(digits)) match = true;
                        }
                        if (match) {
                            if (info.isPassthroughInput()) return passthroughIntent(c, id);
                            return new Intent(Intent.ACTION_VIEW, TvContract.buildChannelsUriForInput(id));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (!HomeKeys.allowed(c, "input:" + target)) return null;
        return passthroughIntent(c, target);
    }

    /**
     * Inputs or Night Glass in the shared slot. The incoming tile is shown before focus moves to
     * it, and the outgoing one hidden only after: a GONE view can't take focus, and hiding the
     * focused one first sent focus somewhere else on the board.
     */
    private void showInputsTile(boolean show) {
        inputsAsked = true;
        if (!show && inputs.hasFocus()) screenOff.requestFocus();
        inputs.setVisibility(View.VISIBLE);
        // its whole cell goes, and the others share the row
        ((View) inputs.getParent()).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @SuppressWarnings("unchecked")
    private void applyInputs(Object[] found) {
        if (found == null) {
            // An unavailable service isn't a report of zero inputs. Keep the last good tile
            // (and the return focus of its open sheet) until a successful scan replaces it.
            if (inputsSig == null) showInputsTile(false);
            refreshDevice();
            return;
        }
        List<InputSheet.Source> list = (List<InputSheet.Source>) found[1];
        // Sony and TCL sets can answer with no inputs at all for a while after switching on: asked
        // again a few times before Control Center settles for none
        if (list.isEmpty() && Compat.justBooted() && inputRetries < 5) {
            inputRetries++;
            inputs.removeCallbacks(inputsRetry);
            inputs.postDelayed(inputsRetry, 2000);
        }
        if (found[0].equals(inputsSig)) return;
        inputsSig = (String) found[0];
        sources.clear();
        sources.addAll(list);
        showInputsTile(!sources.isEmpty());
        inputsKnown = !sources.isEmpty();
        InputSheet.Source lead = (InputSheet.Source) found[2];
        if (lead == null) {
            refreshDevice();
            return;
        }
        inputName = lead.name;
        inputs.setGlyph(lead.glyph());
        refreshDevice();
        inputs.setContentDescription(ctx.getString(R.string.inputs_title) + ", " + lead.name + ", " + lead.state + ", "
                + ctx.getResources().getQuantityString(R.plurals.n_sources, sources.size(), sources.size()));
        if (pendingInputs && isOpen && !sources.isEmpty()) {
            pendingInputs = false;
            panel.removeCallbacks(delayedInputs);
            panel.post(delayedInputs);
        }
    }

    private int inputRetries, inputsGen;
    private String inputsSig;
    /** The inputs have been asked for at least once, whatever the answer. */
    private boolean inputsAsked;

    private static int order(TvInputInfo info) {
        return info.getType() == TvInputInfo.TYPE_HDMI ? 0 : info.getType() == TvInputInfo.TYPE_TUNER ? 1 : 2;
    }

    /**
     * The TV's own tuner (antenna, cable, satellite): a tuner input from the system itself, not a
     * channel app (Pluto TV and the like also call themselves tuners).
     */
    static boolean builtInTuner(TvInputInfo info) {
        if (info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_TUNER) return false;
        android.content.pm.ServiceInfo si = info.getServiceInfo();
        return si != null && si.applicationInfo != null && (si.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    /**
     * A tuner opens on its channels in the TV's own Live TV app (explicit MIME type matches Live
     * Channels / Google TV Live rather than a generic content:// handler); falls back to an untyped
     * system TV app, then setup, then any allowed untyped handler.
     */
    private Intent tunerIntent(TvInputInfo info) {
        android.net.Uri channels = TvContract.buildChannelsUriForInput(info.getId());
        Intent typed = new Intent(Intent.ACTION_VIEW).setDataAndType(channels, TvContract.Channels.CONTENT_TYPE);
        if (Compat.resolvesAllowed(ctx, typed)) return typed;
        Intent setup = null;
        try {
            setup = info.createSetupIntent();
        } catch (RuntimeException ignored) {
        }
        Intent untyped = new Intent(Intent.ACTION_VIEW, channels);
        if (resolvesToSystem(ctx, untyped)) return untyped;
        if (setup != null && Compat.resolvesAllowed(ctx, setup)) return setup;
        return Compat.resolvesAllowed(ctx, untyped) ? untyped : typed;
    }

    private static boolean resolvesToSystem(Context c, Intent i) {
        if (!Compat.resolvesAllowed(c, i)) return false;
        android.content.pm.ResolveInfo ri = c.getPackageManager().resolveActivity(i, 0);
        return ri != null && ri.activityInfo != null && ri.activityInfo.applicationInfo != null
                && (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    /** The port as the TV names it, "HDMI 2" spelt one way whatever the firmware's habit. */
    private String port(TvInputInfo info) {
        return String.valueOf(info.loadLabel(ctx)).replaceAll("(?i)^hdmi\\s*(\\d)", "HDMI $1");
    }

    /** A name you gave the input wins; otherwise the device's own name over HDMI-CEC; otherwise the port's. */
    private String label(TvInputInfo info, String port) {
        CharSequence custom = android.os.Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(ctx) : null;
        if (custom != null && custom.length() > 0) return String.valueOf(custom);
        return Cec.name(ctx, port);
    }

    void showInputs() {
        if (!isOpen || sources.isEmpty()) return;
        attachSheet(inputSheet);
        onlySheet(inputSheet);
        boardAway();
        inputSheet.open(sources);
    }

    private void hideInputs() {
        inputSheet.close();
        if (sheetOpen()) return;
        if (directInput && quick != null && returnStop == quick.device) {
            showQuick(quick.device);
            return;
        }
        boardBack();
        if (!inputs.isShown() || !inputs.requestFocus()) focusBoard();
    }

    /** Opens the Quick Actions sheet directly (from HomeActivity, Spotlight, or shortcuts). */
    void openQuickActions() {
        showQuickActions();
    }

    private void showQuickActions() {
        if (!isOpen) return;
        attachSheet(actionsSheet);
        onlySheet(actionsSheet);
        boardAway();
        actionsSheet.open();
    }

    private void hideQuickActions() {
        actionsSheet.close();
        if (sheetOpen()) return;
        boardBack();
        refreshNightGlass();
        actionsBtn.requestFocus();
    }

    /** The preset name for a dim and warmth; Quick Actions shows the same words, so both ask here. */
    static String nightPresetLabel(Context c, int dim, int warm) {
        switch (nightPresetIndex(dim, warm)) {
            case 0: return c.getString(R.string.night_glass_off);
            case 1: return c.getString(R.string.night_glass_evening);
            case 2: return c.getString(R.string.night_glass_cinema);
            default: return c.getString(R.string.night_glass_late);
        }
    }

    private static int nightPresetIndex(int dim, int warm) {
        if (dim <= 0 && warm <= 0) return 0;
        if (dim <= 30 && warm <= 60) return 1;
        return dim <= 55 && warm <= 85 ? 2 : 3;
    }

    /** Off, Evening, Cinema, Late, then off again; saves the next step and answers with the HUD line for it. */
    static String nextNightPreset(Context c) {
        int d = NightGlass.dim(c), w = NightGlass.warm(c);
        int nextD, nextW;
        int current = nightPresetIndex(d, w);
        if (current == 0) {
            nextD = 25;
            nextW = 50;
        } else if (current == 1) {
            nextD = 45;
            nextW = 75;
        } else if (current == 2) {
            nextD = 65;
            nextW = 95;
        } else {
            nextD = 0;
            nextW = 0;
        }
        NightGlass.set(c, nextD, nextW);
        return nextD == 0 && nextW == 0
                ? c.getString(R.string.night_glass) + "  ·  " + c.getString(R.string.night_glass_off)
                : c.getString(R.string.night_glass) + "  ·  " + nightPresetLabel(c, nextD, nextW)
                + " (" + c.getString(R.string.night_glass_value, nextD, NightGlass.kelvinFor(nextW)) + ")";
    }

    private void refreshNightGlass() {
        refreshDevice();
        if (board == null) return;
        int d = NightGlass.dim(ctx), w = NightGlass.warm(ctx);
        String preset = nightPresetLabel(ctx, d, w), name = ctx.getString(R.string.night_glass);
        night.show(R.drawable.ic_moon, d > 0 || w > 0 ? name + "  ·  " + preset : name);
        // warmth alone still shows as on, at its first step
        night.level(d > 0 ? d / (float) NightGlass.MAX_DIM : w > 0 ? .08f : 0f);
        night.setContentDescription(name + ", " + preset);
        refreshActionsBtn();
    }

    private void stepNight(int by) {
        setNight(NightGlass.dim(ctx) + by * 10);
    }

    /** Dimmer and warmer together, as Quick actions has it: the first step warms, the last one lets it all go. */
    private void setNight(int dim) {
        int was = NightGlass.dim(ctx), warm = NightGlass.warm(ctx), next = NightGlass.clampDim(dim);
        int nextWarm = next == 0 ? 0 : warm == 0 ? 50 : warm;
        if (next == was && nextWarm == warm) return;
        NightGlass.set(ctx, next, nextWarm);
        refreshNightGlass();
    }

    private void cycleNightGlass() {
        String msg = nextNightPreset(ctx);
        refreshNightGlass();
        host.hud(R.drawable.ic_moon, msg);
    }

    private void turnNightGlassOff() {
        NightGlass.set(ctx, 0, 0);
        refreshNightGlass();
        host.hud(R.drawable.ic_moon, ctx.getString(R.string.night_glass) + "  ·  " + ctx.getString(R.string.night_glass_off));
    }

    private void toggleNightGlassQuick() {
        if (NightGlass.active(ctx)) {
            NightGlass.set(ctx, 0, 0);
            host.hud(R.drawable.ic_moon, ctx.getString(R.string.night_glass) + "  ·  " + ctx.getString(R.string.night_glass_off));
        } else {
            NightGlass.set(ctx, 35, 50);
            host.hud(R.drawable.ic_moon, ctx.getString(R.string.night_glass) + "  ·  "
                    + ctx.getString(R.string.night_glass_value, 35, NightGlass.kelvinFor(50)));
        }
        refreshNightGlass();
    }

    private void refreshActionsBtn() {
        boolean game = QuickActions.gameModeOn(ctx);
        actionsBtn.value(game ? ctx.getString(R.string.game_mode) : "");
        String base = ctx.getString(R.string.quick_actions);
        actionsBtn.setContentDescription(game ? base + ", " + ctx.getString(R.string.game_mode_on) : base);
    }

    private void openInputById(String inputId) {
        if (inputId == null || inputId.isEmpty()) {
            showInputs();
            return;
        }
        for (InputSheet.Source s : sources) {
            if (inputId.equals(s.id) || inputId.equalsIgnoreCase(s.port) || inputId.equalsIgnoreCase(s.name)) {
                if (HomeKeys.allowed(ctx, "input:" + s.id)) launch(s.intent, actionsSheet);
                return;
            }
        }
        Intent resolved = resolveInputIntent(ctx, inputId);
        if (resolved != null) launch(resolved, actionsSheet);
    }

    private boolean sheetOpen() {
        return board != null && (wifiSheet.isOpen() || btSheet.isOpen() || inputSheet.isOpen() || notesSheet.isOpen() || actionsSheet.isOpen());
    }

    /**
     * One sheet at a time, the one asked for last: any other closes, and one still on its way (the
     * Inputs or Bluetooth sheet just after opening) no longer comes. Two in the same place would have
     * Back bring the board up under the other, with the focus on it.
     */
    private void onlySheet(View keep) {
        if (keep != null && !expanded) showBoard(null);
        pendingInputs = false;
        panel.removeCallbacks(delayedWifi);
        panel.removeCallbacks(delayedBt);
        panel.removeCallbacks(delayedInputs);
        if (keep != wifiSheet && wifiSheet.isOpen()) wifiSheet.close();
        if (keep != btSheet && btSheet.isOpen()) btSheet.close();
        if (keep != inputSheet && inputSheet.isOpen()) inputSheet.close();
        if (keep != notesSheet && notesSheet.isOpen()) notesSheet.close();
        if (keep != actionsSheet && actionsSheet.isOpen()) actionsSheet.close();
    }

    /**
     * Focus to whatever is showing: the open sheet, or the board's first button. Sending it to the
     * board while a sheet covered it (or while the board faded out under one) left the focus
     * somewhere no one could see.
     */
    private void focusBoard() {
        if (actionsSheet.isOpen()) actionsSheet.requestFocus();
        else if (inputSheet.isOpen()) inputSheet.requestFocus();
        else if (notesSheet.isOpen()) notesSheet.requestFocus();
        else if (btSheet.isOpen()) btSheet.requestFocus();
        else if (wifiSheet.isOpen()) wifiSheet.requestFocus();
        else if (!expanded && quick != null) {
            if (!quick.hasFocus()) quick.first().requestFocus();
        }
        else wifi.requestFocus();
    }

    // ---- actions -----------------------------------------------------------------------------

    private void launch(Intent i, View from) {
        if (!overlay) host.closeCc(false);
        host.open(i, from);
    }

    private void standby() {
        if (Power.screenOff(ctx)) host.closeCc(false);
        else host.hud(R.drawable.ic_info, ctx.getString(R.string.standby_needs_setup_settings_set));
    }

    void cycleSleep() {
        long left = Power.sleepLeftMs(ctx);
        // with no way to switch the TV off, a timer would only fade the sound out and leave it on
        if (left <= 0 && !Power.canSleep(ctx)) {
            host.hud(R.drawable.ic_info, ctx.getString(R.string.the_sleep_timer_needs_setup));
            return;
        }
        // first, when something with an end is playing: sleep when it ends
        if (left <= 0 && Power.setSleepAtEnd(ctx)) {
            Power.offerWarnings(ctx);
            refreshSleep();
            host.hud(R.drawable.ic_moon, ctx.getString(R.string.tv_sleeps_when_this_ends, duration((int) Math.ceil(Power.sleepLeftMs(ctx) / 60_000.0))));
            return;
        }
        // from "when this ends", on to the usual steps
        if (Power.atEnd(ctx)) left = 0;
        int cur = (int) Math.ceil(left / 60_000.0), next = 0;
        for (int step : SLEEP_STEPS) {
            if (step > cur) {
                next = step;
                break;
            }
        }
        if (cur >= SLEEP_STEPS[SLEEP_STEPS.length - 1]) next = 0;
        Power.setSleep(ctx, next);
        if (next > 0 && left <= 0) Power.offerWarnings(ctx);
        refreshSleep();
        host.hud(R.drawable.ic_moon, next == 0 ? ctx.getString(R.string.sleep_timer_off) : ctx.getString(R.string.tv_will_fade_out_and_sleep, duration(next)));
    }

    private static String duration(int min) {
        return Words.minutes(min);
    }

    // ---- widgets -----------------------------------------------------------------------------

    /** Round toggle: tinted when on, translucent when off; focus lifts it and draws a bright rim. */
    static final class Round extends View {
        Runnable onClick, onLongClick;
        private Drawable glyph;
        private int iconId;
        private final int activeColor;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), focusRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on, pressed, longFired;
        private float focus;
        private int lastTint = Integer.MIN_VALUE;
        private final Pad.Lift lift = new Pad.Lift(this, new Pad.Lift.Host() {
            @Override
            public float lifted() {
                return Ui.FOCUS_SCALE_CONTROL;
            }

            @Override
            public void fill(float f) {
                focus = f;
                invalidate();
            }
        });

        Round(Context c, int iconRes, int activeColor) {
            super(c);
            this.activeColor = activeColor;
            setGlyph(iconRes);
            setFocusable(true);
            setClickable(true);
            focusRim.setStyle(Paint.Style.STROKE);
            focusRim.setColor(0xFFFFFFFF);
        }

        /** A round button at rest: the pane's own light tile. */
        private static final int OFF = SidePane.TILE;

        private static void drawKey(Canvas canvas, float x, float y, float r, Paint p) {
            canvas.drawCircle(x, y, r * .92f, p);
        }

        void setGlyph(int res) {
            if (iconId == res) return;
            glyph = getContext().getDrawable(res).mutate();
            iconId = res;
            lastTint = Integer.MIN_VALUE;
            invalidate();
        }

        void setOn(boolean v) {
            on = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = Math.min(getWidth(), getHeight()) / 2f - Ui.dpf(4), cx = getWidth() / 2f, cy = getHeight() / 2f;
            // on: a soft halo of its colour behind it (HIGH); off: smoked glass with a hairline
            if (on && !Ui.light && focus < 1f) {
                fill.setColor(Ui.withAlpha(activeColor, Math.round(70 * (1f - focus))));
                drawKey(c, cx, cy, r + Ui.dpf(3), fill);
            }
            // focused, it lights white as every other control does; its glyph keeps its colour when on
            fill.setColor(Ui.mix(on ? activeColor : OFF, 0xF2FFFFFF, focus));
            drawKey(c, cx, cy, r, fill);
            if (focus > 0f) {
                focusRim.setStrokeWidth(Ui.dpf(Ui.highContrast ? 2f : 1.5f));
                focusRim.setAlpha(Math.round(230 * focus));
                drawKey(c, cx, cy, r + Ui.dpf(2f), focusRim);
            }
            int tint = Ui.mix(0xFFFFFFFF, on ? activeColor : Pad.DARK, focus);
            if (tint != lastTint) {
                lastTint = tint;
                glyph.setTint(tint);
            }
            int s = Math.round(r * 0.8f);
            glyph.setBounds(Math.round(cx - s / 2f), Math.round(cy - s / 2f), Math.round(cx + s / 2f), Math.round(cy + s / 2f));
            glyph.draw(c);
        }

        @Override
        public boolean performClick() {
            super.performClick();
            if (onClick != null) {
                onClick.run();
                return true;
            }
            return false;
        }

        @Override
        public boolean performLongClick() {
            if (onLongClick != null) {
                onLongClick.run();
                return true;
            }
            return super.performLongClick();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return super.onTouchEvent(e);
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                setLongClickable(onLongClick != null);
                lift.press(true);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                lift.press(false);
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onFocusChanged(boolean gained, int direction, Rect previous) {
            super.onFocusChanged(gained, direction, previous);
            if (!gained) pressed = false;
            lift.focus(gained);
        }

        /** Its fade goes straight onto its draws, as the board's own does. */
        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDetachedFromWindow() {
            lift.stop();
            super.onDetachedFromWindow();
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            if (Pad.isConfirm(code)) {
                if (e.getRepeatCount() == 0) {
                    e.startTracking();
                    pressed = true;
                    // a hold whose long press moved the focus away never had its release here
                    longFired = false;
                    lift.press(true);
                }
                return true;
            }
            return super.onKeyDown(code, e);
        }

        @Override
        public boolean onKeyLongPress(int code, KeyEvent e) {
            if (Pad.isConfirm(code) && onLongClick != null) {
                longFired = true;
                lift.press(false);
                onLongClick.run();
                return true;
            }
            return super.onKeyLongPress(code, e);
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            if (Pad.isConfirm(code)) {
                // a release whose press began elsewhere presses nothing
                boolean click = pressed && !longFired && !e.isCanceled();
                if (pressed && !longFired) lift.press(false);
                pressed = false;
                longFired = false;
                if (click && onClick != null) onClick.run();
                return true;
            }
            return super.onKeyUp(code, e);
        }
    }

    /** The meter sits between the readout and the speaker. Up/down change volume, OK mutes. */
    final class Slider extends SidePane.Bar {
        private int value;
        private boolean muted;
        private int lastTouchVol = -1;

        Slider(Context c) {
            super(c, 0xFFF4F4F5);
        }

        private boolean fixedVolume() {
            if (audio == null) return false;
            try {
                return audio.isVolumeFixed();
            } catch (RuntimeException e) {
                return false;
            }
        }

        private void toggleMute() {
            if (audio == null) return;
            if (fixedVolume()) {
                host.hud(R.drawable.ic_volume_off, ctx.getString(R.string.volume_fixed_hint));
                return;
            }
            try {
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
                } else {
                    //noinspection deprecation
                    audio.setStreamMute(AudioManager.STREAM_MUSIC, !muted);
                }
            } catch (RuntimeException ex) {
                host.hud(R.drawable.ic_volume_off, ctx.getString(R.string.volume_fixed_hint));
                Trouble.caught("mute", ex);
            }
            sync();
        }

        void sync() {
            if (audio == null) return;
            int max, cur;
            boolean isMuted;
            try {
                max = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                // Android 5 can't say whether it's muted, only how loud: silent counts as muted there
                isMuted = android.os.Build.VERSION.SDK_INT >= 23 ? audio.isStreamMute(AudioManager.STREAM_MUSIC) : cur == 0;
            } catch (RuntimeException e) {
                return;
            }
            value = cur;
            muted = isMuted;
            float level = muted ? 0f : value / (float) max;
            setContentDescription(ctx.getString(R.string.volume) + " " + (muted ? 0 : value));
            show(muted || value == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume,
                    muted ? ctx.getString(R.string.focus_muted) : String.valueOf(value));
            if (quick != null) quick.volume(isMuted ? ctx.getString(R.string.focus_muted) : getContentDescription(), level, isMuted);
            level(level);
        }

        void adjust(int step, boolean repeat) {
            if (audio == null) return;
            if (fixedVolume()) {
                if (!repeat) host.hud(R.drawable.ic_volume_off, ctx.getString(R.string.volume_fixed_hint));
                return;
            }
            try {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        step > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
            } catch (RuntimeException ex) {
                if (!repeat) host.hud(R.drawable.ic_volume_off, ctx.getString(R.string.volume_fixed_hint));
                Trouble.caught("volume", ex);
            }
            sync();
        }

        @Override
        void step(int by, boolean repeat) {
            adjust(by, repeat);
        }

        @Override
        void press() {
            toggleMute();
        }

        @Override
        void drag(float level) {
            if (audio == null || lastTouchVol == -2) return;
            try {
                if (fixedVolume()) throw new IllegalStateException();
                int target = Math.round(level * Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
                if (target == lastTouchVol) return;
                lastTouchVol = target;
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                sync();
            } catch (RuntimeException ex) {
                lastTouchVol = -2;
                host.hud(R.drawable.ic_volume_off, ctx.getString(R.string.volume_fixed_hint));
            }
        }

        @Override
        void dragEnd() {
            lastTouchVol = -1;
        }
    }

}

package app.aura.home;

import android.app.Activity;
import android.content.Intent;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;
import java.util.Scanner;

import app.aura.home.SettingsRail.Group;

/** Browse a task on the left, then its controls on the right. Detail pages retain their own Back path. */
final class SettingsPanel implements SettingsRail.Host {
    interface Host {
        Backdrop backdrop();

        List<AppRepo.App> apps();

        default List<String[]> inputs() { return java.util.Collections.emptyList(); }

        void applied(String what);

        default void layoutChanged(HomeArrangement.Undo change) {}

        /** What's new in this version, as it's shown after an update. */
        default void whatsNew() {}

        /** Settings give way to the page every widget is added from. */
        default void openGallery() {}

        /** Light mode about to go off on a small TV: a word of warning first; {@code turnOff} if they go ahead. */
        void warnLightOff(Runnable turnOff);

        void open(Intent intent, View from);

        boolean type(String text);

        void hud(int icon, String text);

        /** Who's watching, in place of Settings. */
        void whoIsWatching();

        /** Launches Aura's built-in interactive screensaver stage directly over Home. */
        default void startScreensaver() {
        }

        /** A remote-control action sent from the phone / Aura Companion; returns true when handled. */
        default boolean remoteAction(String action, JSONObject payload) {
            return false;
        }
    }

    final FrameLayout panel;
    GlassFrame veil;
    private final Activity act;
    /** The request code for the beat glow's sound permission, answered in HomeActivity. */
    static final int BEAT_ASK = 42;
    private static final Object SECTION_TAG = new Object();
    private final Host host;
    private LinearLayout head, right, rows;
    private ScrollView scroll;
    private ScrollRail rail;
    private TextView kicker, title, note, help, heading;
    private float helpSize;
    private View helpRule;
    private SettingsStylePreview stylePreview;
    private SettingsRail categories;
    private Group group = Group.HOME;
    private final String[] lastOption = new String[Group.values().length];
    private int tileDraft = -1;
    private String previewOwner;
    private int headWidth;
    private EditText city;
    /** The page on show: "" for the main list, else "apps", "widgets", "wallpaper", "drop" or "updates". */
    private String page = "";
    private boolean confirmClear;
    /** The photo whose removal waits for a second OK. */
    private String confirmPhoto;
    /** The profile whose removal waits for a second OK. */
    private String confirmProfile;
    /** Remove Aura waits for a second OK. */
    private boolean confirmRemove;
    /** "Checking…" while Block ads confirms the filter works; null otherwise. */
    private String shieldNote;
    /** What the text field is for: "city", "dns", "profile", "pin" or "tmdb". */
    private String inputFor = "city";
    /** Focused row tag saved before opening the text field so dismissal restores focus cleanly. */
    private String inputReturnTag;
    private interface Stepper {
        void step(int dir);
    }
    /** Left/Right steppers for focused multi-value cycler rows on the current page. */
    private final java.util.Map<String, Stepper> steppers = new java.util.HashMap<>();
    /** Speeds measured by Find the fastest, by hostname; -1 when unreachable. */
    private final java.util.Map<String, Long> probed = new java.util.HashMap<>();
    private final java.util.Set<String> blocksAds = new java.util.HashSet<>();
    private boolean probing;
    private Updater.Release release;
    private String updateState = "", updateNote = "";
    // set up on this TV: the last connection's result, and how far setup got
    private String adbState = "", setupNote = "";
    private boolean setupRunning, confirmAdbOff;
    // remote buttons: waiting for a press; the button pressed, waiting for its app; a removal waiting for a second OK
    private boolean teachingKey;
    private int[] newKey;
    private String confirmKey;
    private Runnable approvalPoll, teachTimeout;
    private Drop drop;
    private View dropCard;
    private TextView dropTitle, dropSub;
    private HomeActivity.Meter dropMeter;
    private LinearLayout dropThumbs;
    /** The Photos page's thumbnails while it's open, the forty last shown: one let go leaves its row's picture too. */
    private final java.util.LinkedHashMap<String, android.graphics.Bitmap> thumbs = new java.util.LinkedHashMap<String, android.graphics.Bitmap>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, android.graphics.Bitmap> eldest) {
            if (size() <= THUMBS_KEPT) return false;
            View row = SettingsPanel.this.rows.findViewWithTag("p:" + eldest.getKey());
            View iv = row != null ? row.findViewWithTag("thumb") : null;
            if (iv instanceof android.widget.ImageView) ((android.widget.ImageView) iv).setImageDrawable(null);
            return true;
        }
    };
    private static final int THUMBS_KEPT = 40;

    SettingsPanel(Activity a, Host h) {
        act = a;
        host = h;
        panel = new FrameLayout(a) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }

            @Override
            public boolean dispatchKeyEvent(android.view.KeyEvent e) {
                if (handleSettingsKey(e)) return true;
                return super.dispatchKeyEvent(e);
            }
        };
        panel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        panel.setVisibility(View.GONE);
    }

    private void buildContent(Activity a, Host h) {
        veil = new GlassFrame(a, h.backdrop(), 0, 0.74f);
        veil.saturation = .55f;
        veil.addView(new AuraVista(a, false));
        veil.edgeLight = false;
        veil.setFocusable(false);
        panel.addView(veil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int safeW = Ui.screenWdp - Ui.insetLeft - Ui.insetRight;
        int width = Math.min(960, safeW - (Ui.isCompact() ? 32 : Math.round(.12f * safeW)));
        int gap = Ui.isCompact() ? 12 : 32;
        int headWidthDp = (width - gap) / 3;
        int rightWidthDp = width - gap - headWidthDp;
        int leftMarginDp = Ui.insetLeft + (safeW - width) / 2;
        int rightMarginDp = Ui.insetRight + (safeW - width) / 2;
        headWidth = Ui.dp(headWidthDp);
        int textMaxW = Math.max(Ui.dp(130), headWidth - Ui.dp(20));

        head = new LinearLayout(a) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        head.setOrientation(LinearLayout.VERTICAL);
        // Detail pages use the category column for the breadcrumb and description.
        head.setGravity(Gravity.TOP);
        LinearLayout mast = new LinearLayout(a);
        mast.setGravity(Gravity.CENTER_VERTICAL);
        mast.addView(new Horizon.Mark(a), Ui.dp(36), Ui.dp(36));
        TextView brand = Ui.text(a, 30, Ui.semibold, Ui.IVORY);
        brand.setText(R.string.settings);
        brand.setPadding(Ui.dp(12), 0, 0, 0);
        Ui.shrinkToWidth(brand, 18);
        mast.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(mast, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(48)));
        hero = new FrameLayout(a);
        heroBg = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0});
        heroBg.setCornerRadius(Ui.dpf(13));
        hero.setBackground(heroBg);
        heroGlyph = new android.widget.ImageView(a);
        heroGlyph.setColorFilter(0xFFFFFFFF);
        hero.addView(heroGlyph, new FrameLayout.LayoutParams(Ui.dp(25), Ui.dp(25), Gravity.CENTER));
        LinearLayout.LayoutParams hel = new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(50));
        hel.topMargin = Ui.dp(22);
        hel.bottomMargin = Ui.dp(14);
        head.addView(hero, hel);
        kicker = Ui.caps(a, 10, Horizon.accent(), 0.14f);
        kicker.setSingleLine(true);
        kicker.setEllipsize(TextUtils.TruncateAt.END);
        kicker.setMaxWidth(headWidth);
        kicker.setText("AURA");
        head.addView(kicker);
        title = Ui.text(a, 36, Ui.semibold, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setLetterSpacing(-0.04f);
        head.addView(title, lp(0, 4));
        note = Ui.text(a, 14, Ui.regular, 0xD9FFFFFF);
        note.setSingleLine(false);
        // German runs long: a fifth line, and an ellipsis rather than a sentence cut mid-word
        note.setMaxLines(5);
        note.setEllipsize(android.text.TextUtils.TruncateAt.END);
        note.setMaxWidth(textMaxW);
        note.setLineSpacing(Ui.dpf(3), 1f);
        head.addView(note, lp(0, 12));
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(headWidth, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START);
        hl.leftMargin = Ui.dp(leftMarginDp);
        hl.topMargin = Ui.dp(Ui.insetTop + Ui.TEXT_SAFE_Y);
        hl.bottomMargin = Ui.dp(Ui.insetBottom + Ui.TEXT_SAFE_Y);
        panel.addView(head, hl);

        right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable pane = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xdb252b38, 0xe311141d});
        pane.setCornerRadius(Ui.dpf(28));
        pane.setStroke(Ui.hair(), 0x1effffff);
        right.setBackground(pane);
        right.setPadding(Ui.dp(6), Ui.dp(10), Ui.dp(6), Ui.dp(10));
        heading = Ui.text(a, 25, Ui.semibold, Ui.IVORY);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setLetterSpacing(-.025f);
        heading.setPadding(Ui.dp(29), 0, Ui.dp(16), 0);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(heading, 16);
        right.addView(heading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(44)));
        city = new EditText(a);
        city.setSingleLine(true);
        city.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        city.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        city.setHint(act.getString(R.string.type_a_city_then_ok));
        city.setTextColor(0xFFFFFFFF);
        city.setHintTextColor(0x66FFFFFF);
        city.setTextSize(13);
        city.setTypeface(Ui.medium);
        city.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(14), Ui.dp(8));
        android.graphics.drawable.GradientDrawable field = new android.graphics.drawable.GradientDrawable();
        field.setColor(0x1FFFFFFF);
        field.setCornerRadius(Ui.dpf(14));
        field.setStroke(Math.max(1, Ui.hair()), 0x40FFFFFF);
        city.setBackground(field);
        city.setVisibility(View.GONE);
        city.setOnEditorActionListener((v, id, e) -> {
            if (e != null && e.getAction() != android.view.KeyEvent.ACTION_DOWN) return true;
            // the same field takes a city for the weather or a hostname for Block ads
            if ("dns".equals(inputFor)) setCustomDns(city.getText().toString().trim());
            else if ("profile".equals(inputFor)) addProfile(city.getText().toString().trim());
            else if ("tmdb".equals(inputFor)) setTmdbKey(city.getText().toString().trim());
            else if ("pin".equals(inputFor)) setPin(city.getText().toString().trim());
            else findCity(city.getText().toString().trim());
            return true;
        });
        // as wide as the cards under it
        LinearLayout.LayoutParams fieldAt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(40));
        fieldAt.leftMargin = fieldAt.rightMargin = Ui.dp(14);
        right.addView(city, fieldAt);
        // the list melts away at its top and bottom while there is more that way. Its padding there is
        // the rows' own: Android fades inside the list's, and would slice a row past it
        scroll = new ScrollView(a) {
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) {
                // a focused row is always brought clear of the faded edge
                android.graphics.Rect m = new android.graphics.Rect(r);
                m.top -= Ui.dp(EDGE);
                m.bottom += Ui.dp(EDGE);
                return super.computeScrollDeltaToGetChildRectOnScreen(m);
            }

            @Override
            protected void onScrollChanged(int l, int t, int oldl, int oldt) {
                super.onScrollChanged(l, t, oldl, oldt);
                wantThumbs();
                syncRail();
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(EDGE));
        scroll.setClipToPadding(false);
        scroll.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        scroll.setClipChildren(false);
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            syncRail();
        });
        rows = new LinearLayout(a) {
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, Ui.dp(8), 0, Ui.dp(8));
        rows.setClipChildren(false);
        // rows come, go and hide as pages build, and each time the list is laid out again
        rows.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            regroup();
            wantThumbs();
            syncRail();
        });
        scroll.addView(rows, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout listBox = new FrameLayout(a);
        listBox.setClipChildren(false);
        listBox.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rail = new ScrollRail(a);
        // kept in the layout: shown from within a layout pass, a view that was GONE would have no size
        rail.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams srl = new FrameLayout.LayoutParams(Ui.dp(4), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        srl.rightMargin = Ui.dp(3);
        srl.topMargin = Ui.dp(10);
        srl.bottomMargin = Ui.dp(10);
        listBox.addView(rail, srl);
        right.addView(listBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        helpRule = Ui.rule(a, 0x19FFFFFF);
        LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.hair());
        divider.leftMargin = divider.rightMargin = Ui.dp(22);
        divider.topMargin = Ui.dp(4);
        right.addView(helpRule, divider);
        help = Ui.text(a, 13, Ui.medium, 0xDFEDF4FF);
        helpSize = help.getTextSize();
        help.setGravity(Gravity.CENTER_VERTICAL);
        help.setSingleLine(false);
        help.setMaxLines(3);
        help.setPadding(Ui.dp(29), Ui.dp(5), Ui.dp(22), 0);
        help.setEllipsize(TextUtils.TruncateAt.END);
        help.setLineSpacing(Ui.dpf(2), 1f);
        right.addView(help, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(Ui.textScale > 1.05f ? 64 : 52)));
        // overscan-safe full height inside 27 dp top/bottom safe margins
        FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(Ui.dp(rightWidthDp), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL);
        rl.rightMargin = Ui.dp(rightMarginDp);
        rl.topMargin = hl.topMargin;
        rl.bottomMargin = hl.bottomMargin;
        panel.addView(right, rl);
        veil.setOnTouchListener(new View.OnTouchListener() {
            private float dx, dy;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                if (!isOpen()) return false;
                float x = ev.getX(), y = ev.getY();
                if (inside(head, x, y) || inside(categories, x, y) || inside(right, x, y)) return false;
                int action = ev.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    dx = x;
                    dy = y;
                    return true;
                }
                if (action == android.view.MotionEvent.ACTION_UP) {
                    float slop = Ui.dpf(18);
                    if (Math.abs(x - dx) <= slop && Math.abs(y - dy) <= slop) stepBackOrClose();
                    return true;
                }
                return action == android.view.MotionEvent.ACTION_MOVE;
            }
        });
    }

    private static boolean inside(View v, float x, float y) {
        return v != null && v.getVisibility() == View.VISIBLE
                && x >= v.getLeft() && x <= v.getRight() && y >= v.getTop() && y <= v.getBottom();
    }

    private void stepBackOrClose() {
        if (act instanceof HomeActivity) act.onBackPressed();
        else if (!back()) close();
    }

    /** The old "home" deep link lands in Home screen options, a normal open on the rail. */
    private boolean atRoot() {
        return page.isEmpty() || page.equals("home");
    }

    private void showCategories() {
        if (categories == null) {
            stylePreview = new SettingsStylePreview(act);
            categories = new SettingsRail(act, stylePreview, this);
            panel.addView(categories, new FrameLayout.LayoutParams((FrameLayout.LayoutParams) head.getLayoutParams()));
        }
        categories.setVisibility(View.VISIBLE);
        categories.select(group);
        heading.setText(group.title);
        showRailHint();
    }

    private void showRailHint() {
        categories.guide(group == Group.HOME);
        help.setText(R.string.settings_enter);
    }

    @Override public void select(Group next) {
        if (!atRoot() || !isOpen()) return;
        cancelTilePreview();
        if (group != next) {
            disarm();
            group = next;
            scroll.scrollTo(0, 0);
            build();
        } else {
            showRailHint();
        }
    }

    @Override public void enter() {
        if (!focusTag(lastOption[group.ordinal()])) focusFirst();
    }

    private void focusCategory() {
        if (confirmRemove) {
            disarm();
            build();
        }
        categories.focusGroup();
    }

    private boolean handleSettingsKey(KeyEvent e) {
        if (!isOpen()) return false;
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (city.getVisibility() == View.VISIBLE) return false;
        if (atRoot() && categories.hasFocus()) return false;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            String tag = focusedTag();
            Stepper st = tag != null ? steppers.get(tag) : null;
            if (st != null) {
                // one step a press: a held arrow would flip the layout, relayout the grid or rewrite
                // the TV's settings twenty times a second. Only the bedtime clock runs on when held.
                if (down && (e.getRepeatCount() == 0 || tag.equals("bt_time"))) st.step(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            }
            if (atRoot()) {
                if (down && e.getRepeatCount() == 0 && code == KeyEvent.KEYCODE_DPAD_LEFT) focusCategory();
                return true;
            }
            return false;
        }
        if (atRoot() && (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP)) {
            if (down) {
                int step = code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                // Include off-screen options without letting a column edge send focus across the gap.
                View current = rows.getFocusedChild();
                if (current == null) return false;
                for (int i = rows.indexOfChild(current) + step; i >= 0 && i < rows.getChildCount(); i += step) {
                    View v = rows.getChildAt(i);
                    if (v.getVisibility() == View.VISIBLE && v.isFocusable() && v.requestFocus()) break;
                }
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP) {
            if (down) jumpRows(-5);
            return true;
        }
        if (code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN) {
            if (down) jumpRows(5);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1) {
            if (down) jumpSection(-1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_R1) {
            if (down) jumpSection(1);
            return true;
        }
        return false;
    }

    private void jumpRows(int delta) {
        int count = rows.getChildCount();
        if (count == 0) return;
        java.util.List<View> focusables = new java.util.ArrayList<>();
        View cur = rows.getFocusedChild();
        int curIdx = -1;
        for (int i = 0; i < count; i++) {
            View c = rows.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && c.isFocusable()) {
                if (c == cur) curIdx = focusables.size();
                focusables.add(c);
            }
        }
        if (focusables.isEmpty()) return;
        int next = curIdx < 0 ? 0 : Math.max(0, Math.min(focusables.size() - 1, curIdx + delta));
        focusables.get(next).requestFocus();
    }

    private void jumpSection(int dir) {
        int count = rows.getChildCount();
        if (count == 0) return;
        View cur = rows.getFocusedChild();
        int curPos = cur != null ? rows.indexOfChild(cur) : -1;
        if (dir > 0) {
            for (int i = Math.max(0, curPos + 1); i < count; i++) {
                if (SECTION_TAG.equals(rows.getChildAt(i).getTag())) {
                    for (int j = i + 1; j < count; j++) {
                        View v = rows.getChildAt(j);
                        if (v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                            v.requestFocus();
                            return;
                        }
                    }
                }
            }
            for (int i = count - 1; i >= 0; i--) {
                View v = rows.getChildAt(i);
                if (v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                    v.requestFocus();
                    return;
                }
            }
            return;
        }
        int curSec = -1;
        for (int i = curPos - 1; i >= 0; i--) {
            if (SECTION_TAG.equals(rows.getChildAt(i).getTag())) {
                curSec = i;
                break;
            }
        }
        if (curSec >= 0) {
            for (int j = curSec + 1; j < count; j++) {
                View v = rows.getChildAt(j);
                if (v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                    if (j < curPos) {
                        v.requestFocus();
                        return;
                    }
                    break;
                }
            }
        }
        int prevSec = -1;
        for (int i = curSec - 1; i >= 0; i--) {
            if (SECTION_TAG.equals(rows.getChildAt(i).getTag())) {
                prevSec = i;
                break;
            }
        }
        int start = prevSec >= 0 ? prevSec + 1 : 0;
        for (int j = start; j < count; j++) {
            View v = rows.getChildAt(j);
            if (v.getVisibility() == View.VISIBLE && v.isFocusable()) {
                v.requestFocus();
                return;
            }
        }
    }

    /** Fills and submits the panel's text field if it's currently open. */
    boolean typeIntoField(String text) {
        if (!isOpen() || city.getVisibility() != View.VISIBLE || text == null || text.isEmpty()) return false;
        city.setText(text);
        city.setSelection(city.length());
        city.onEditorAction("city".equals(inputFor) ? EditorInfo.IME_ACTION_SEARCH : EditorInfo.IME_ACTION_DONE);
        return true;
    }

    private boolean open;
    private String builtPage = "";
    private Group builtGroup;

    boolean isOpen() {
        return open && panel.getVisibility() == View.VISIBLE;
    }

    void open() {
        openPage("", null);
    }

    /**
     * Opened straight on {@code at} (a widget's "Choose cards" opens Widgets, the remote's profile
     * button Profiles): Back from that page leaves Settings, back to where you were, rather than
     * up to a main list you never saw. Pages further in still lead back to it first.
     */
    void open(String at) {
        String target = at == null ? "" : at;
        openPage(target, target);
    }

    private void openPage(String at, String entryPage) {
        if (veil == null) buildContent(act, host);
        open = true;
        page = at;
        entry = at.isEmpty() ? null : entryPage;
        group = Group.HOME;
        java.util.Arrays.fill(lastOption, null);
        clearTileDraft();
        dropFrom = null;
        saverFrom = null;
        photosFromWall = false;
        inputReturnTag = null;
        disarm();
        tvHomeCache = null;
        catsEmpty.clear();
        inputNames.clear();
        // a fresh visit starts at the top, not where the last one was scrolled to
        builtPage = at;
        scroll.scrollTo(0, 0);
        panel.animate().cancel();
        veil.animate().cancel();
        veil.getChildAt(0).invalidate();
        if ("drop".equals(at)) {
            openDrop(null);
        } else {
            build();
        }
        // First focus never waits for a delayed column or a staggered row animation.
        panel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        panel.setVisibility(View.VISIBLE);
        veil.setAlpha(1f);
        panel.setAlpha(Ui.calm() ? 1f : 0f);
        if (!Ui.calm()) panel.animate().alpha(1f).setStartDelay(0).setDuration(150).setInterpolator(Ui.EASE_DECEL).start();
        rows.animate().cancel();
        rows.setAlpha(1f);
        rows.setTranslationX(0f);
        if (page.isEmpty()) categories.focusGroup();
        else if (!"drop".equals(at)) focusFirst();
    }

    /** The first row that takes focus: section labels don't. */
    private void focusFirst() {
        for (int i = 0; i < rows.getChildCount(); i++) if (rows.getChildAt(i).isFocusable() && rows.getChildAt(i).requestFocus()) return;
    }

    private void focusNearest(int previous) {
        int count = rows.getChildCount();
        if (count == 0) return;
        int index = Math.max(0, Math.min(previous, count - 1));
        for (int distance = 0; distance < count; distance++) {
            View next = rows.getChildAt(index + distance);
            if (next != null && next.isFocusable() && next.requestFocus()) return;
            if (distance > 0) {
                View before = rows.getChildAt(index - distance);
                if (before != null && before.isFocusable() && before.requestFocus()) return;
            }
        }
    }

    /** The page Settings was opened straight on, or null. */
    private String entry;
    /** Sub-page that opened Drop ("actions", "bedtime" or "wallpaper"), so Back steps back to it. */
    private String dropFrom;
    /** Sub-page that opened Screensaver ("wallpaper"), so Back steps back to it. */
    private String saverFrom;
    /** True when Your photos was opened straight from Wallpaper rather than through Drop. */
    private boolean photosFromWall;
    /** True while an ADB screensaver write is running off the main thread. */
    private boolean saverBusy;

    /** Straight to one page, as when Android's screensaver settings hand over to Aura. */
    void show(String p) {
        go(p);
    }

    /** Opens straight to the app picker for a held remote button. */
    void openKeyPicker(int code, int scan) {
        newKey = new int[]{code, scan};
        open("keys");
    }

    /** Redraws the page on show, after something outside changed what it says. */
    void refresh() {
        catsEmpty.clear();
        if (categories != null) categories.releasePreview();
        if (isOpen()) build();
    }

    void close() {
        open = false;
        clearTileDraft();
        if (categories != null) categories.releasePreview();
        dropFrom = null;
        saverFrom = null;
        photosFromWall = false;
        inputReturnTag = null;
        hideKeyboard();
        city.setVisibility(View.GONE);
        city.setText("");
        inputFor = "city";
        panel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        authToken = null;
        thumbs.clear();
        flushSourcesApply();
        rows.removeCallbacks(picksLater);
        rows.removeCallbacks(installerSilent);
        if (approvalPoll != null) {
            rows.removeCallbacks(approvalPoll);
            approvalPoll = null;
        }
        if (teachTimeout != null) {
            rows.removeCallbacks(teachTimeout);
            teachTimeout = null;
        }
        stopDrop();
        // closed while waiting for a remote button: the next press stays an ordinary one
        if (teachingKey || newKey != null) {
            teachingKey = false;
            newKey = null;
            HomeKeys.stopTeaching();
        }
        panel.animate().alpha(0f).setStartDelay(0).setDuration(Ui.reduceMotion ? 0 : Ui.CLOSE).setInterpolator(Ui.SOFT)
                .withEndAction(() -> {
                    if (!open) {
                        panel.setVisibility(View.GONE);
                        rows.removeAllViews();
                        steppers.clear();
                        rowHelp.clear();
                    }
                }).start();
    }

    /** Back leaves the city field, then the hidden-apps page; returns false when the panel should close. */
    boolean back() {
        if (tileDraft >= 0) {
            cancelTilePreview();
            return true;
        }
        if (city.getVisibility() == View.VISIBLE) {
            city.setVisibility(View.GONE);
            hideKeyboard();
            build();
            focusReturn(null);
            return true;
        }
        if (page.equals(entry) && !(page.equals("keys") && (newKey != null || teachingKey))) return false;
        if (atRoot()) {
            if (categories.hasFocus()) return false;
            focusCategory();
            return true;
        }
        if (page.equals("photos")) {
            // the photo list sits under From your phone, or straight from Wallpaper
            confirmPhoto = null;
            if (photosFromWall) {
                photosFromWall = false;
                go("wallpaper", "wall:photos");
                return true;
            }
            // the "Your photos" row is gone once the last one is removed: focus falls back to the first row
            go("drop", "photos");
            return true;
        }
        if (page.equals("drop") && ("actions".equals(dropFrom) || "bedtime".equals(dropFrom) || "wallpaper".equals(dropFrom))) {
            String target = dropFrom;
            dropFrom = null;
            stopDrop();
            go(target, target.equals("actions") ? "companion_actions" : target.equals("bedtime") ? "bt_phone" : "wall:photos");
            return true;
        }
        if (page.equals("screensaver") && "wallpaper".equals(saverFrom)) {
            saverFrom = null;
            go("wallpaper", "wall:saver");
            return true;
        }
        if (page.equals("bedtime")) {
            go("profiles", "bedtime");
            return true;
        }
        if (page.equals("debloat")) {
            dbConfirm = null;
            go("tv", "debloat");
            return true;
        }
        if (page.equals("cat")) {
            go("cats", "cat:" + catId);
            return true;
        }
        if (page.equals("sources")) {
            go("wallpaper", "sources");
            return true;
        }
        if (page.equals("unsplashphone")) {
            stopDrop();
            go("sources", Gallery.unsplashKey(act).isEmpty() ? "src:unsplash" : "src:key");
            return true;
        }
        if (page.equals("fanartphone")) {
            stopDrop();
            go("sources", "src:fanart");
            return true;
        }
        if (page.equals("art")) {
            // opened from an app's tile: back to the home screen, not Settings
            stopDrop();
            return false;
        }
        if (page.equals("pair")) {
            stopDropNow();
            go("tv", "adb:pair");
            return true;
        }
        if (page.equals("news") || page.equals("newscountry")) {
            if (page.equals("news")) go("widgets", "w:news");
            else go("news", "n:country");
            return true;
        }
        if (page.equals("genres") || page.equals("tmdbphone") || page.equals("tmdbauth")) {
            String was = page;
            if (was.equals("tmdbphone")) stopDrop();
            authToken = null;
            if (approvalPoll != null) {
                rows.removeCallbacks(approvalPoll);
                approvalPoll = null;
            }
            go("picks", was.equals("genres") ? "pk:genres" : was.equals("tmdbphone") ? "pk:phone" : "pk:auth");
            return true;
        }
        if (page.equals("keys")) {
            if (newKey != null || teachingKey) {
                newKey = null;
                teachingKey = false;
                if (teachTimeout != null) {
                    rows.removeCallbacks(teachTimeout);
                    teachTimeout = null;
                }
                HomeKeys.stopTeaching();
                build();
                focusTag("keys:add");
                return true;
            }
        }
        if (!page.isEmpty()) {
            String was = page;
            if (was.equals("drop") || was.equals("backup") || was.equals("trouble")) stopDrop();
            go("", was.equals("apps") ? "hidden" : was);
            return true;
        }
        return false;
    }

    /**
     * Every "Press OK again" is forgotten. One armed on a page and left there must not fire on a
     * single press next time the page is seen, least of all Remove Aura or a profile's removal.
     */
    private void disarm() {
        confirmRetire = confirmRemove = confirmAdbOff = confirmSignOut = confirmClear = confirmClearTrouble = confirmCatDelete = false;
        confirmProfile = confirmPhoto = confirmKey = dbConfirm = null;
    }

    /** The keyboard for a field just shown, unless it was hidden again before this ran: on a TV it would take the remote. */
    private void keyboardFor(View v) {
        v.post(() -> {
            if (v.getVisibility() != View.VISIBLE || !v.hasFocus()) return;
            Compat.keyboard(v, true);
        });
    }

    void go(String p) {
        go(p, null);
    }

    private void go(String p, String targetTag) {
        if ("wallpaper".equals(page) && !"wallpaper".equals(p)) flushSourcesApply();
        clearTileDraft();
        if (p.isEmpty()) {
            if ("home".equals(entry)) p = "home";
            if ("role".equals(targetTag) || "tv".equals(targetTag)) group = Group.TV;
            if (HomeShortcut.KEY.equals(targetTag)) group = Group.REMOTE;
        } else if (p.equals("home")) group = Group.HOME;
        if ("drop".equals(p)) {
            boolean back = page.equals("photos");
            photosFromWall = false;
            openDrop(targetTag);
            slidePage(back);
            return;
        }
        if (!"photos".equals(p)) {
            dropFrom = null;
            photosFromWall = false;
        }
        if (!"screensaver".equals(p)) saverFrom = null;
        disarm();
        if (p.equals("tv")) tvHomeCache = null;
        if (p.equals("home") || p.equals("cats")) catsEmpty.clear();
        if (p.equals("apps")) inputNames.clear();
        boolean back = p.isEmpty() || p.equals("home") || page.equals("photos") && (p.equals("drop") || p.equals("wallpaper"))
                || page.equals("bedtime") && p.equals("profiles")
                || page.equals("drop") && (p.equals("actions") || p.equals("bedtime") || p.equals("wallpaper"))
                || page.equals("screensaver") && p.equals("wallpaper")
                || page.equals("cat") && p.equals("cats")
                || page.equals("news") && p.equals("widgets") || page.equals("newscountry") && p.equals("news")
                || page.equals("sources") && p.equals("wallpaper")
                || (page.equals("unsplashphone") || page.equals("fanartphone")) && p.equals("sources")
                || page.equals("debloat") && p.equals("tv")
                || page.equals("pair") && p.equals("tv")
                || (page.equals("genres") || page.equals("tmdbphone") || page.equals("tmdbauth")) && p.equals("picks");
        page = p;
        build();
        slidePage(back);
        if (targetTag != null && focusTag(targetTag)) return;
        if (page.isEmpty()) {
            categories.focusGroup();
            return;
        }
        focusFirst();
    }

    // ---- pages -------------------------------------------------------------------------------

    /** A short directional cue, interruptible on every key. */
    private void slidePage(boolean back) {
        if (!isOpen()) return;
        rows.animate().cancel();
        rows.setAlpha(1f);
        rows.setTranslationX(Ui.calm() ? 0f : Ui.dp(back ? -10 : 10));
        if (!Ui.calm()) rows.animate().translationX(0f).setStartDelay(0).setDuration(140).setInterpolator(Ui.EASE_DECEL).start();
    }

    /** Breadcrumb kicker above the title: "AURA" on root, "SETTINGS  ›  PARENT" on child pages. */
    private String breadcrumb(String p) {
        if (p == null || p.isEmpty()) return act.getString(R.string.settings);
        String parent = null;
        if (p.equals("widgets") || p.equals("cats") || p.equals("apps") || p.equals("picks")) {
            parent = act.getString(R.string.settings_apps_widgets);
        } else if (p.equals("a11y")) {
            parent = act.getString(R.string.settings_view_speed);
        } else if (p.equals("actions") || p.equals("keys") || p.equals("companion") || p.equals(HomeShortcut.KEY)
                || p.equals("drop") && dropFrom == null) {
            parent = act.getString(R.string.settings_remote_devices);
        } else if (p.equals("wallpaper")) {
            parent = act.getString(R.string.home_screen);
        } else if (p.equals("tv") || p.equals("role") || p.equals("shield") || p.equals("screensaver") && saverFrom == null) {
            parent = act.getString(R.string.settings_tv);
        } else if (p.equals("backup") || p.equals("trouble") || p.equals("updates")) {
            parent = act.getString(R.string.settings_about);
        } else if (p.equals("profiles")) {
            parent = act.getString(R.string.settings_profile_weather);
        } else if (p.equals("news")) {
            parent = act.getString(R.string.widgets);
        } else if (p.equals("newscountry")) {
            parent = act.getString(R.string.widget_news);
        } else if (p.equals("cat")) {
            parent = act.getString(R.string.categories);
        } else if (p.equals("sources")) {
            parent = act.getString(R.string.wallpaper);
        } else if (p.equals("unsplashphone") || p.equals("fanartphone")) {
            parent = act.getString(R.string.photo_sources);
        } else if (p.equals("bedtime")) {
            parent = act.getString(R.string.profiles);
        } else if (p.equals("photos")) {
            parent = act.getString(photosFromWall ? R.string.wallpaper : R.string.from_your_phone);
        } else if (p.equals("debloat") || p.equals("pair")) {
            parent = act.getString(R.string.set_up_on_this_tv);
        } else if (p.equals("genres") || p.equals("tmdbphone") || p.equals("tmdbauth")) {
            parent = act.getString(R.string.tonights_pick);
        } else if (p.equals("drop") && "actions".equals(dropFrom)) {
            parent = act.getString(R.string.quick_actions);
        } else if (p.equals("drop") && "bedtime".equals(dropFrom)) {
            parent = act.getString(R.string.bedtime_schedule);
        } else if (p.equals("drop") && "wallpaper".equals(dropFrom)) {
            parent = act.getString(R.string.wallpaper);
        } else if (p.equals("screensaver") && "wallpaper".equals(saverFrom)) {
            parent = act.getString(R.string.wallpaper);
        } else {
            return act.getString(R.string.settings);
        }
        java.util.Locale loc = java.util.Locale.getDefault();
        return act.getString(R.string.settings) + "  ›  " + parent;
    }

    private void detailTitle(int label) {
        detailTitle(act.getString(label));
    }

    private void detailTitle(CharSequence text) {
        heading.setText(text);
        Ui.fitLines(title, text, headWidth, 2, 25, 16);
    }

    /** Hidden inputs' names, asked of the TV once a visit to Hidden apps: each is a call into Android. */
    private final java.util.Map<String, String> inputNames = new java.util.HashMap<>();

    private void build() {
        String keep = focusedTag();
        int keepIndex = rows.indexOfChild(rows.getFocusedChild());
        final int sy = scroll.getScrollY();
        final boolean samePage = page.equals(builtPage) && (!atRoot() || builtGroup == group);
        builtPage = page;
        builtGroup = group;
        if (!samePage || !"tiles".equals(keep) || !Profiles.current(act).equals(previewOwner)) clearTileDraft();
        rows.removeAllViews();
        steppers.clear();
        rowHelp.clear();
        if (!page.equals("photos")) thumbs.clear();
        kicker.setText(breadcrumb(page));
        note.setMaxLines(page.equals("updates") ? 18 : 9);
        // the release notes have the whole column to themselves
        boolean showHelp = !page.equals("updates");
        helpRule.setVisibility(showHelp ? View.VISIBLE : View.GONE);
        help.setVisibility(showHelp ? View.VISIBLE : View.GONE);
        help.setText("");
        head.setVisibility(atRoot() ? View.GONE : View.VISIBLE);
        heading.setVisibility(View.VISIBLE);
        title.setVisibility(View.GONE);
        if (!atRoot()) heading.setText(group.title);
        if (atRoot()) {
            showCategories();
        } else {
            if (categories != null) categories.setVisibility(View.GONE);
            kicker.setTextColor(Horizon.accent());
            hero(page);
        }
        if (page.equals("apps")) {
            detailTitle(R.string.hidden_apps);
            note.setText(act.getString(R.string.hidden_apps_leave_your_grid));
            // inputs hidden from home first (hold OK on an input's tile), by their name on this TV
            android.media.tv.TvInputManager tim = (android.media.tv.TvInputManager) act.getSystemService(android.content.Context.TV_INPUT_SERVICE);
            java.util.Set<String> hiddenSet = Prefs.hidden(act);
            for (String h : hiddenSet) {
                if (!h.startsWith("input:")) continue;
                String name = inputNames.get(h);
                if (name == null) {
                    android.media.tv.TvInputInfo info;
                    try {
                        info = tim == null ? null : tim.getTvInputInfo(h.substring(6));
                    } catch (RuntimeException e) {
                        info = null;
                    }
                    name = info != null ? String.valueOf(info.loadLabel(act)) : act.getString(R.string.an_input);
                    inputNames.put(h, name);
                }
                add(name, act.getString(R.string.hidden_ok_shows_it), h, () -> {
                    Prefs.hide(act, h, false);
                    host.applied("inputs");
                    build();
                });
            }
            for (AppRepo.App a : host.apps()) {
                boolean hidden = hiddenSet.contains(a.pkg);
                add(a.label, hidden ? act.getString(R.string.hidden) : act.getString(R.string.shown), "app:" + a.pkg, null, () -> {
                    Prefs.hide(act, a.pkg, !Prefs.hidden(act).contains(a.pkg));
                    host.applied("apps");
                    build();
                }, !hidden);
            }
        } else if (atRoot() && group == Group.HOME) {
            boolean tvos = Prefs.tvos(act);
            // the two styles: Aura's own (sidebar, widgets, apps) or Apple TV's (apps alone on a dock)
            addCycler(act.getString(R.string.style), act.getString(tvos ? R.string.settings_style_tvos : R.string.settings_style_aura), "layout", dir -> {
                Prefs.switchLayout(act);
                host.applied("layout");
                build();
                focusTag("layout");
            });
            boolean lightGlass = Prefs.lightHomeGlass(act);
            addCycler(act.getString(R.string.home_appearance), act.getString(lightGlass ? R.string.home_appearance_light : R.string.home_appearance_dark),
                    Prefs.HOME_APPEARANCE, dir -> {
                        Prefs.set(act, Prefs.HOME_APPEARANCE, !Prefs.lightHomeGlass(act));
                        host.applied("home_appearance");
                        build();
                        focusTag(Prefs.HOME_APPEARANCE);
                    });
            steppers.put("tiles", this::previewTiles);
            add(act.getString(R.string.tiles), tileLabel(), "tiles", this::chooseTiles);
            add(act.getString(R.string.wallpaper), wallpaperSummary(), "wallpaper", () -> go("wallpaper"));
            section(act.getString(R.string.apps));
            final int gi = Math.max(0, Prefs.gridCols(act) - 5);
            addCycler(act.getString(R.string.app_size), act.getString(Prefs.GRID_NAMES[gi]), "grid", dir -> {
                // OK / Left / Right steps through the sizes; the grid is laid out again behind the panel
                Prefs.of(act).edit().putInt(Prefs.GRID, Prefs.GRID_COLS[Compat.mod(gi + dir, Prefs.GRID_COLS.length)]).apply();
                host.applied("apps");
                build();
                focusTag("grid");
            });
            // the tvOS home is two rows, the rest in All Apps: only the Aura style's grid goes further
            if (!tvos) {
                addCycler(act.getString(R.string.apps_beyond_two_rows), act.getString(Prefs.on(act, Prefs.GRID_PAGES)
                        ? R.string.pages_to_the_side : R.string.scroll_down), Prefs.GRID_PAGES, dir -> {
                    Prefs.set(act, Prefs.GRID_PAGES, !Prefs.on(act, Prefs.GRID_PAGES));
                    host.applied("apps");
                    build();
                    focusTag(Prefs.GRID_PAGES);
                });
            } else {
                boolean ds = Prefs.dockSidebar(act);
                add(act.getString(R.string.sidebar), act.getString(ds ? R.string.shown : R.string.hidden), "dockside", null, () -> {
                    Prefs.of(act).edit().putBoolean(Prefs.DOCK_SIDEBAR, !Prefs.dockSidebar(act)).apply();
                    host.applied("layout");
                    build();
                    focusTag("dockside");
                }, ds);
            }
            final int ni = Math.max(0, java.util.Arrays.asList(Prefs.NAME_MODES).indexOf(Prefs.nameMode(act)));
            addCycler(act.getString(R.string.app_names), act.getString(Prefs.NAME_LABELS[ni]), "names", dir -> {
                String next = Prefs.NAME_MODES[Compat.mod(ni + dir, Prefs.NAME_MODES.length)];
                Prefs.of(act).edit().putString(Prefs.NAME_MODE, next).putBoolean(Prefs.NAMES_ALWAYS, "always".equals(next)).apply();
                host.applied("names");
                build();
                focusTag("names");
            });
        } else if (atRoot() && group == Group.APPS) {
            boolean tvos = Prefs.tvos(act);
            int totalW = HomeActivity.WIDGET_IDS.length;
            int hiddenW = Prefs.hiddenWidgets(act).size();
            boolean wShown = (!tvos || Prefs.dockWidgets(act)) && hiddenW < totalW;
            add(act.getString(R.string.widgets), !wShown ? act.getString(R.string.hidden_clean) : hiddenW == 0 ? act.getString(R.string.all_shown) : act.getString(R.string.n_of_m_shown, Math.max(0, totalW - hiddenW), totalW), "widgets", () -> go("widgets"));
            int shown = 0;
            for (Categories.Cat k : Categories.all(act)) if (!k.hidden && !catEmpty(k)) shown++;
            add(act.getString(R.string.categories), act.getResources().getQuantityString(R.plurals.n_tabs, shown, shown), "cats", () -> go("cats"));
            add(act.getString(R.string.hidden_apps), String.valueOf(Prefs.hidden(act).size()), "hidden", () -> go("apps"));
            if (!Profiles.kids(act)) add(act.getString(R.string.shows_name), "", "myshows",
                    () -> act.startActivity(new Intent(act, MyShows.class)));
            section(act.getString(R.string.what_shows));
            // the plainest home: your apps and the wall, no widgets and no app cards (continue
            // watching, an app's rows); widgets and the shelf also have individual controls
            boolean only = !wShown && !Prefs.on(act, Prefs.TOP_SHELF);
            add(act.getString(R.string.only_apps), act.getString(only ? R.string.on : R.string.off), "onlyapps", null, () -> {
                boolean on = !only;
                android.content.SharedPreferences.Editor e = Prefs.of(act).edit().putBoolean(Prefs.TOP_SHELF, !on);
                if (tvos) e.putBoolean(Prefs.DOCK_WIDGETS, !on);
                if (!tvos || !on) {
                    java.util.Set<String> s = on ? new java.util.HashSet<>() : Prefs.defaultHiddenWidgets();
                    if (on) java.util.Collections.addAll(s, HomeActivity.WIDGET_IDS);
                    e.putStringSet(Prefs.WIDGETS_HIDDEN, s);
                }
                e.apply();
                host.applied("shelf");
                host.applied("widgets");
                build();
                focusTag("onlyapps");
            }, only);
            // an app's own cards above it when it has focus (JioHotstar's rows, YouTube's videos); off for only apps
            toggle(act.getString(R.string.app_cards), Prefs.TOP_SHELF, act.getString(R.string.on), act.getString(R.string.hidden_clean), "shelf");
            // Tonight's pick and Watch: films and series to choose from, not offered in a kids' profile.
            // Watch is a tile among the apps; switched off, nothing of it runs or is kept
            if (!Profiles.kids(act)) {
                add(act.getString(R.string.tonights_pick), act.getString(Prefs.on(act, Prefs.PICKS) ? R.string.on : R.string.off), "picks", () -> go("picks"));
                toggle(act.getString(R.string.watch), Prefs.WATCH, act.getString(R.string.on), act.getString(R.string.off), "watch");
            }
            toggle(act.getString(R.string.live_picture_on_input_tiles), Prefs.INPUT_PREVIEW, act.getString(R.string.on), act.getString(R.string.off), "inputs");
        } else if (atRoot() && group == Group.DISPLAY) {
            boolean anyA11y = Prefs.accessibilityPresetOn(act)
                    || Prefs.on(act, Prefs.LARGE_TEXT)
                    || Prefs.on(act, Prefs.HIGH_CONTRAST)
                    || Prefs.on(act, Prefs.REDUCE_MOTION);
            add(act.getString(R.string.accessibility_section), act.getString(anyA11y ? R.string.on : R.string.off), "a11y", () -> go("a11y"));
            addNightGlass("night");
            toggle(act.getString(R.string.parallax_icons), Prefs.PARALLAX, act.getString(R.string.on), act.getString(R.string.off), "parallax");
            toggle(act.getString(R.string.adaptive_tint), Prefs.ADAPTIVE_TINT, act.getString(R.string.on), act.getString(R.string.off), "tint");
            section(act.getString(R.string.speed));
            // stillness for slow TVs; Auto decides from the TV's memory and chip
            String lm = Perf.mode(act);
            addCycler(act.getString(R.string.light_mode), lm.equals("auto") ? act.getString(R.string.auto_value, Perf.lowEnd(act) ? act.getString(R.string.on_for_this_tv) : act.getString(R.string.off_for_this_tv)) : lm.equals("on") ? act.getString(R.string.on) : act.getString(R.string.off), "light", dir -> {
                int cur = Math.max(0, java.util.Arrays.asList(Perf.MODES).indexOf(Perf.mode(act)));
                final String next = Perf.MODES[Compat.mod(cur + dir, Perf.MODES.length)];
                Runnable set = () -> {
                    Perf.set(act, next);
                    host.applied("light");
                    build();
                    focusTag("light");
                };
                // off on a TV that needs it: asked once more, kindly, before the stutter comes back
                if (next.equals("off") && Perf.lowEnd(act)) host.warnLightOff(set);
                else set.run();
            });
            steppers.put("anim", dir -> cycleAnim(dir, false));
            add(act.getString(R.string.animations), animLabel(), "anim", () -> cycleAnim(1, true));
        } else if (atRoot() && group == Group.REMOTE) {
            // switched by Aura where setup allowed it; elsewhere, Android's own Accessibility screen does it
            // how late the TV hands over remote releases while Aura watches the keys: some firmware adds a lot
            int lag = Prefs.device(act).getInt("keys_lag", 0);
            boolean hkOn = HomeKeys.on(act);
            add(act.getString(R.string.home_button_in_apps), hkOn ? lag >= 150 ? act.getString(R.string.remote_ms_late, lag) : act.getString(R.string.on) : act.getString(R.string.off), "homekeys", null, () -> {
                if (!HomeKeys.set(act, !HomeKeys.on(act))) {
                    Intent a11yPage = HomeRole.accessibilityPage(act);
                    if (a11yPage == null && Trouble.fireTv(act)) {
                        go("tv");
                        return;
                    }
                    host.open(a11yPage != null ? a11yPage : new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), panel);
                    return;
                }
                build();
                focusTag("homekeys");
            }, hkOn);
            // where Android sends Home to another launcher, the service can send it to Aura instead
            if (hkOn && !HomeRole.held(act)) {
                add(act.getString(R.string.home_goes_to), HomeKeys.takeover(act) ? "Aura" : HomeRole.other(act), "takeover", () -> {
                    HomeKeys.setTakeover(act, !HomeKeys.takeover(act));
                    build();
                    focusTag("takeover");
                });
            }
            // pictures need the service above, and Android 11
            if (android.os.Build.VERSION.SDK_INT >= 30 && hkOn) {
                boolean prevOn = Previews.on(act);
                add(act.getString(R.string.pictures_in_the_switcher), act.getString(prevOn ? R.string.on : R.string.off), "previews", null, () -> {
                    Previews.set(act, !Previews.on(act));
                    host.hud(R.drawable.ic_check, Previews.on(act) ? act.getString(R.string.kept_only_on_this_tv) : act.getString(R.string.pictures_deleted));
                    build();
                    focusTag("previews");
                }, prevOn);
            }
            if (hkOn) {
                if (HomeKeys.canUseNative(act)) {
                    boolean nativeKeys = Prefs.device(act).getBoolean(HomeKeys.NATIVE_VOLUME, false);
                    rowHelp.put("tvkeys", act.getString(R.string.tv_keys_detail));
                    add(act.getString(R.string.tv_keys), act.getString(nativeKeys ? R.string.on : R.string.off),
                            "tvkeys", null, () -> {
                        HomeKeys.setNative(act, !nativeKeys);
                        build();
                        focusTag("tvkeys");
                    }, nativeKeys);
                }
                boolean vf = HomeKeys.volumeFixOn(act);
                if (HomeKeys.volumeTapFirst()) rowHelp.put("volfix", act.getString(R.string.held_volume_fix_tap));
                else rowHelp.remove("volfix");
                add(act.getString(R.string.held_volume_fix), vf ? act.getString(R.string.on) : act.getString(R.string.off), "volfix", null, () -> {
                    HomeKeys.setVolumeFix(act, !HomeKeys.volumeFixOn(act));
                    build();
                    focusTag("volfix");
                }, vf);
                int n = HomeKeys.keys(act).size();
                add(act.getString(R.string.remote_buttons), n == 0 ? act.getString(R.string.give_a_button_an_app) : act.getResources().getQuantityString(R.plurals.buttons_with_apps, n, n), "keys", () -> go("keys"));
            }
            if (!Profiles.kids(act)) add(act.getString(R.string.home_ok_opens),
                    HomeShortcut.label(act), HomeShortcut.KEY, () -> go(HomeShortcut.KEY));
            Intent finder = RemoteKeys.finder(act);
            if (finder != null) {
                add(act.getString(R.string.find_my_remote), act.getString(R.string.find_my_remote_sub), "find_remote", () -> host.open(finder, panel));
            }
            section(act.getString(R.string.settings_connections));
            int mine = Mine.count(act);
            add(act.getString(R.string.from_your_phone), mine > 0 ? act.getString(R.string.n_of_m_on_the_tv, mine, Mine.keep(act)) : act.getString(R.string.photos_gifs_apps), "drop", this::openDrop);
            List<QuickActions.Action> qaList = QuickActions.all(act);
            boolean gmOn = QuickActions.gameModeOn(act);
            String qaSummary = gmOn
                    ? (qaList.isEmpty() ? act.getString(R.string.game_mode_on) : act.getString(R.string.game_mode_on) + " · " + qaList.size())
                    : (qaList.isEmpty() ? act.getString(R.string.off) : String.valueOf(qaList.size()));
            add(act.getString(R.string.quick_actions), qaSummary, "actions", () -> go("actions"));
            toggle(act.getString(R.string.play_from_phones_pcs), Prefs.DLNA, act.getString(R.string.on), act.getString(R.string.off), "dlna");
            add(act.getString(R.string.aura_companion), act.getString(!AuraLink.available ? R.string.coming_soon
                    : AuraLink.isEnabled(act) ? R.string.on : R.string.off), "companion", () -> go("companion"));
        } else if (page.equals("profiles")) {
            detailTitle(R.string.profiles);
            note.setText(act.getString(R.string.everyone_gets_their_own_app));
            String cur = Profiles.current(act);
            for (Profiles.Profile pr : Profiles.all(act)) {
                add(pr.name, pr.id.equals(cur) ? act.getString(R.string.in_use) : act.getString(R.string.switch_word), "pr:" + pr.id, () -> {
                    if (pr.id.equals(Profiles.current(act))) return;
                    Profiles.use(act, pr.id);
                    host.hud(R.drawable.ic_check, act.getString(R.string.hello_name, pr.name));
                    host.applied("profile");
                });
            }
            if (Profiles.all(act).size() < Profiles.MAX) add(act.getString(R.string.add_a_profile), act.getString(R.string.type_a_name), "pr:add", this::askProfile);
            // a profile for kids: grown-up things (Settings, hiding, uninstalling) ask for the parents' PIN
            for (Profiles.Profile pr : Profiles.all(act)) {
                if (Profiles.MAIN.equals(pr.id)) continue;
                add(act.getString(R.string.name_is_for_kids, pr.name), pr.kids ? act.getString(R.string.on_pin_for_grown_up) : act.getString(R.string.off), "pr:kids:" + pr.id, null, () -> {
                    if (!pr.kids && !Profiles.hasPin(act)) {
                        pinFor = pr.id;
                        askPin();
                        return;
                    }
                    Profiles.setKids(act, pr.id, !pr.kids);
                    if (pr.id.equals(Profiles.current(act))) host.applied("profile");
                    build();
                    focusTag("pr:kids:" + pr.id);
                }, pr.kids);
            }
            // a kids profile restored from a backup onto a TV with no PIN yet: the row is still the way to set one
            boolean anyKids = false;
            for (Profiles.Profile pr : Profiles.all(act)) anyKids |= pr.kids;
            if (Profiles.hasPin(act) || anyKids) add(act.getString(R.string.parents_pin), act.getString(Profiles.hasPin(act) ? R.string.change : R.string.set_one), "pr:pin", () -> {
                pinFor = null;
                askPin();
            });
            if (!Profiles.kids(act)) {
                add(act.getString(R.string.bedtime_schedule), Bedtime.summary(act), "bedtime", () -> go("bedtime"));
            }
            for (Profiles.Profile pr : Profiles.all(act)) {
                if (Profiles.MAIN.equals(pr.id)) continue;
                add(act.getString(R.string.remove_name, pr.name), ("pr:del:" + pr.id).equals(confirmProfile) ? act.getString(R.string.press_ok_again) : "", "pr:del:" + pr.id, () -> {
                    String tag = "pr:del:" + pr.id;
                    if (!tag.equals(confirmProfile)) {
                        confirmProfile = tag;
                        build();
                        return;
                    }
                    confirmProfile = null;
                    boolean wasCurrent = pr.id.equals(Profiles.current(act));
                    Profiles.remove(act, pr.id);
                    host.hud(R.drawable.ic_check, act.getString(R.string.name_removed, pr.name));
                    if (wasCurrent) host.applied("profile");
                    else {
                        build();
                        focusTag("pr:" + Profiles.current(act));
                    }
                });
            }
        } else if (page.equals("widgets")) {
            detailTitle(R.string.widgets);
            boolean tvos = Prefs.tvos(act);
            boolean movable = !tvos && !Ui.isCompact() && !Profiles.kids(act);
            note.setText(act.getString(movable ? R.string.inline_widget_note : R.string.widgets_note_1));
            android.content.SharedPreferences layout = Prefs.of(act);
            java.util.Set<String> hidden = Prefs.hiddenWidgets(act);
            boolean anyOn = (!tvos || Prefs.dockWidgets(act)) && hidden.size() < HomeActivity.WIDGET_IDS.length;
            if (movable) add(act.getString(R.string.gallery_open), "", "w:gallery", host::openGallery);
            add(act.getString(R.string.show_widgets), anyOn ? act.getString(R.string.on) : act.getString(R.string.hidden_clean), "w:all", null, () -> {
                if (tvos) {
                    boolean turnOn = !anyOn;
                    Prefs.of(act).edit().putBoolean(Prefs.DOCK_WIDGETS, turnOn).apply();
                    if (turnOn && hidden.size() >= HomeActivity.WIDGET_IDS.length) {
                        Prefs.of(act).edit().putStringSet(Prefs.WIDGETS_HIDDEN, Prefs.defaultHiddenWidgets()).apply();
                    }
                } else {
                    java.util.Set<String> s = anyOn ? new java.util.HashSet<>() : Prefs.defaultHiddenWidgets();
                    if (anyOn) java.util.Collections.addAll(s, HomeActivity.WIDGET_IDS);
                    Prefs.of(act).edit().putStringSet(Prefs.WIDGETS_HIDDEN, s).apply();
                }
                host.applied("widgets");
                build();
                focusTag("w:all");
            }, anyOn);
            if (movable && anyOn) {
                boolean reset = HomeArrangement.anyHeader(layout) && !Prefs.on(act, Prefs.GRID_PAGES);
                add(act.getString(reset ? R.string.inline_reset : R.string.inline_all),
                        "", "w:layout", () -> {
                    int first = 0;
                    for (int id : Prefs.widgetOrder(act)) if (!hidden.contains(HomeActivity.WIDGET_IDS[id])) {
                        first = id;
                        break;
                    }
                    HomeArrangement.Undo undo = HomeArrangement.undo(layout, HomeArrangement.TAG[first], Prefs.GRID_PAGES);
                    android.content.SharedPreferences.Editor edit = layout.edit();
                    if (reset) {
                        for (String key : HomeArrangement.POSITION) edit.remove(key);
                    } else {
                        int position = 0;
                        for (int id : Prefs.widgetOrder(act)) {
                            if (!hidden.contains(HomeActivity.WIDGET_IDS[id])) {
                                edit.putInt(HomeArrangement.POSITION[id], position);
                                position += 2;
                            }
                        }
                        edit.putBoolean(Prefs.GRID_PAGES, false);
                    }
                    edit.apply();
                    host.layoutChanged(undo);
                    host.applied("widgets");
                    build();
                    focusTag("w:layout");
                });
            }
            for (int i : Prefs.widgetOrder(act)) {
                String id = HomeActivity.WIDGET_IDS[i];
                boolean shown = (!tvos || Prefs.dockWidgets(act)) && !hidden.contains(id);
                boolean inApps = movable && !Prefs.on(act, Prefs.GRID_PAGES) && layout.contains(HomeArrangement.POSITION[i]);
                add(act.getString(HomeActivity.WIDGET_NAMES[i]), act.getString(!shown ? R.string.hidden :
                        inApps ? R.string.inline_widget_label : R.string.shown), "w:" + id, null, () -> {
                    if (tvos && !Prefs.dockWidgets(act)) {
                        // Turn on dock widgets with ONLY the selected widget shown, instead of enabling all widgets at once
                        java.util.Set<String> hideOthers = new java.util.HashSet<>();
                        for (String wid : HomeActivity.WIDGET_IDS) if (!wid.equals(id)) hideOthers.add(wid);
                        Prefs.of(act).edit().putBoolean(Prefs.DOCK_WIDGETS, true)
                                .putStringSet(Prefs.WIDGETS_HIDDEN, hideOthers).apply();
                    } else {
                        Prefs.hideWidget(act, id, !Prefs.hiddenWidgets(act).contains(id));
                    }
                    host.applied("widgets");
                    build();
                    focusTag("w:" + id);
                }, shown);
            }
            if (movable) {
                section(act.getString(R.string.daily_widgets_section));
                for (int d = 0; d < HomeArrangement.DAILY_TAG.length; d++) {
                    final int dailyId = HomeArrangement.HEADER_COUNT + d;
                    final String posKey = HomeArrangement.DAILY_POS[d];
                    final String tag = HomeArrangement.DAILY_TAG[d];
                    final boolean onHome = layout.contains(posKey);
                    final int span = HomeArrangement.spanOf(layout, dailyId);
                    String sizeName = act.getString(span == HomeGrid.LARGE ? R.string.tile_large
                            : span == HomeGrid.WIDE ? R.string.tile_wide : R.string.tile_small);
                    final String rowTag = "w:daily:" + d;
                    add(act.getString(HomeArrangement.DAILY_NAMES[d]),
                            onHome ? act.getString(R.string.inline_widget_label) + " · " + sizeName : act.getString(R.string.off),
                            rowTag, null, () -> {
                                HomeArrangement.Undo undo = new HomeArrangement.Undo(layout, tag, posKey, Prefs.GRID_PAGES);
                                android.content.SharedPreferences.Editor ed = layout.edit();
                                if (onHome) {
                                    ed.remove(posKey);
                                } else {
                                    int pos = 0;
                                    for (String p : HomeArrangement.POSITION) if (layout.contains(p)) pos += 2;
                                    for (String p : HomeArrangement.DAILY_POS) if (layout.contains(p)) pos++;
                                    ed.putInt(posKey, pos).putBoolean(Prefs.GRID_PAGES, false);
                                }
                                ed.apply();
                                host.layoutChanged(undo);
                                host.applied("widgets");
                                build();
                                focusTag(rowTag);
                            }, onHome);
                }
                add(act.getString(R.string.news_region), News.name(act), "w:news", () -> go("news"));
            }
            toggle(act.getString(R.string.stack_pages), Prefs.STACK_AUTO, act.getString(R.string.turn_on_their_own), act.getString(R.string.stay_put), "stack");
            // the stack's extras: today's releases come from the country's schedule, not your account
            toggle(act.getString(R.string.new_today_on_your_apps), Prefs.STACK_NEW, act.getString(R.string.on), act.getString(R.string.off), "cards");
            toggle(act.getString(R.string.suggested_apps), Prefs.STACK_APPS, act.getString(R.string.on), act.getString(R.string.off), "cards");
            // cards turned down from the stack (hold OK on a card): all back at once
            int declined = Taste.declinedCount(act);
            if (declined > 0) add(act.getString(R.string.cards_you_turned_down), act.getString(R.string.n_ok_brings_them_back, declined), "w:forgive", () -> {
                Taste.forgive(act);
                host.applied("widgets");
                host.hud(R.drawable.ic_check, act.getString(R.string.theyre_back_in_the_stack));
                build();
            });
            add(act.getString(R.string.original_order), "", "w:reset", () -> {
                Prefs.setWidgetOrder(act, java.util.Arrays.asList(1, 3, 2, 0));
                Prefs.of(act).edit().putStringSet(Prefs.WIDGETS_HIDDEN, Prefs.defaultHiddenWidgets()).apply();
                host.applied("widgets");
                build();
            });
        } else if (page.equals("news") && !Profiles.kids(act)) {
            detailTitle(R.string.widget_news);
            note.setText(R.string.news_page_note);
            toggle(act.getString(R.string.news_stories), News.AUTO, act.getString(R.string.turn_on_their_own), act.getString(R.string.stay_put), "news");
            lockNews();
            final String cc = News.country(act), chosen = Prefs.of(act).getString(News.REGION, "");
            final boolean here = News.follows(act);
            add(act.getString(R.string.news_country), News.countryName(cc), "n:country", () -> go("newscountry"));
            if (cc.equals("IN")) {
                boolean hi = News.hindi(act);
                add(act.getString(R.string.news_language), hi ? "हिन्दी" : "English", "n:lang", () -> {
                    Prefs.of(act).edit().putString(News.LANGUAGE, hi ? "en" : "hi").apply();
                    newsFrom("n:lang");
                });
            }
            section(act.getString(R.string.news_region));
            String found = News.found(act);
            add(act.getString(R.string.news_here), here ? act.getString(R.string.in_use) + (found.isEmpty() ? "" : " · " + News.name(act)) : found, "n:here",
                    () -> newsFrom("", "", "n:here"));
            if (cc.length() == 2) add(act.getString(R.string.news_all_of, News.countryName(cc)),
                    !here && (chosen.isEmpty() || chosen.equals(News.WHOLE)) ? act.getString(R.string.in_use) : "", "n:all",
                    () -> newsFrom(cc, News.WHOLE, "n:all"));
            for (NewsFeeds.Region r : NewsFeeds.regions(cc)) {
                add(News.shown(r), !here && r.is(chosen) ? act.getString(R.string.in_use) : "", "n:" + r.name,
                        () -> newsFrom(cc, r.name, "n:" + r.name));
            }
        } else if (page.equals("newscountry") && !Profiles.kids(act)) {
            detailTitle(R.string.news_country);
            note.setText(R.string.news_page_note);
            final String cc = News.country(act);
            java.util.List<String> all = new java.util.ArrayList<>(NewsFeeds.countries());
            java.text.Collator order = java.text.Collator.getInstance();
            java.util.Collections.sort(all, (a, b) -> order.compare(News.countryName(a), News.countryName(b)));
            for (String c : all) {
                add(News.countryName(c), c.equals(cc) ? act.getString(R.string.in_use) : "", "nc:" + c, () -> {
                    if (!c.equals(cc)) {
                        // the country the TV is in follows its own state again
                        boolean home = c.equals(Weather.country(act));
                        Prefs.of(act).edit().putString(News.COUNTRY, home ? "" : c).putString(News.REGION, home ? "" : News.WHOLE).apply();
                        host.applied("news");
                    }
                    go("news", "n:country");
                });
            }
        } else if (page.equals("shield")) {
            detailTitle(R.string.block_ads);
            note.setText(act.getString(R.string.ad_and_tracker_servers_get));
            boolean shieldOn = Shield.on(act);
            add(act.getString(R.string.block_ads), shieldNote != null ? shieldNote : shieldOn ? act.getString(R.string.on) : act.getString(R.string.off), "shield:on", null, this::toggleShield, shieldNote != null ? null : shieldOn);
            String current = Shield.host(act);
            boolean custom = true;
            for (String[] f : Shield.FILTERS) {
                if (f[0].equals(current)) custom = false;
                add(f[1], filterValue(f[0], Shield.about(act, f[0]), current), "dns:" + f[0], () -> pickFilter(f[0], f[1]));
            }
            add(act.getString(R.string.your_own_dns), custom ? filterValue(current, current, current) : act.getString(R.string.type_a_hostname), "dns:custom", this::askDns);
            add(act.getString(R.string.find_the_fastest), probing ? act.getString(R.string.measuring) : "", "dns:probe", this::findFastest);
            add(act.getString(R.string.wi_fi_dns_settings), act.getString(R.string.if_this_tv_ignores_private), "dns:wifi",
                    () -> host.open(new Intent(Settings.ACTION_WIFI_SETTINGS), panel));
        } else if (page.equals(HomeShortcut.KEY) && !Profiles.kids(act)) {
            detailTitle(R.string.home_ok);
            note.setText(R.string.home_ok_help);
            String selected = HomeShortcut.id(act);
            shortcutOption("", act.getString(R.string.home_ok_reset), selected);
            shortcutOption("shows:mine", act.getString(R.string.shows_name), selected);
            List<String[]> inputs = host.inputs();
            if (!inputs.isEmpty()) section(act.getString(R.string.inputs_2));
            for (String[] input : inputs) {
                String label = input[1];
                if (input.length > 2 && !label.equals(input[2]) && !input[2].isEmpty()) label += " · " + input[2];
                shortcutOption("input:" + input[0], label, selected);
            }
            section(act.getString(R.string.apps));
            java.util.Set<String> hidden = Prefs.hidden(act);
            for (AppRepo.App app : host.apps()) {
                if (!hidden.contains(app.pkg) && !act.getPackageName().equals(app.pkg) && app.launch != null)
                    shortcutOption(app.pkg, app.label, selected);
            }
        } else if (page.equals("wallpaper")) {
            detailTitle(R.string.wallpaper);
            note.setText(R.string.photographs_that_follow_the_sky);
            section(act.getString(R.string.wall_sec_style));
            toggle(act.getString(R.string.pure_black), Prefs.BLACK, act.getString(R.string.on), act.getString(R.string.off), "photos");
            if (!Prefs.on(act, Prefs.BLACK)) {
                if (Prefs.tvos(act)) {
                    final List<String> wallModes = java.util.Arrays.asList(Prefs.TVOS_WALL_MODES);
                    int wmIdx = Math.max(0, wallModes.indexOf(Prefs.tvosWallMode(act)));
                    addCycler(act.getString(R.string.tvos_wallpaper_style), act.getString(Prefs.TVOS_WALL_NAMES[wmIdx]), Prefs.TVOS_WALL_MODE, dir -> {
                        int cur = Math.max(0, wallModes.indexOf(Prefs.tvosWallMode(act)));
                        String next = wallModes.get(Compat.mod(cur + dir, wallModes.size()));
                        int guard = 0;
                        while ("aerial".equals(next) && (android.os.Build.VERSION.SDK_INT < 24 || Perf.light(act)) && guard++ < wallModes.size()) {
                            cur = wallModes.indexOf(next);
                            next = wallModes.get(Compat.mod(cur + dir, wallModes.size()));
                        }
                        Prefs.of(act).edit().putString(Prefs.TVOS_WALL_MODE, next).apply();
                        if ("aerial".equals(next)) host.hud(R.drawable.ic_info, act.getString(R.string.aerials_use_data));
                        host.applied("tvos_wall");
                        build();
                        focusTag(Prefs.TVOS_WALL_MODE);
                    });
                } else {
                    toggle(act.getString(R.string.photo_sharpness), Prefs.PHOTO_SHARP, act.getString(R.string.on), act.getString(R.string.off), "sharp");
                }
                toggle(act.getString(R.string.sky_moments), Prefs.MOMENTS, act.getString(R.string.on), act.getString(R.string.off), "moments");
                section(act.getString(R.string.wall_sec_sources));
                toggle(act.getString(R.string.fresh_hd_photographs), Prefs.DAILY, act.getString(R.string.on), act.getString(R.string.off), "daily");
                if (Prefs.on(act, Prefs.DAILY)) {
                    final List<String> presets = Gallery.presets(act);
                    String curPreset = Gallery.currentPreset(act);
                    int pIdx = java.util.Arrays.asList(Gallery.PRESETS).indexOf(curPreset);
                    String presetLabel = pIdx >= 0 ? act.getString(Gallery.PRESET_NAMES[pIdx]) : act.getString(R.string.wall_preset_custom);
                    addCycler(act.getString(R.string.wall_preset), presetLabel, "wall:preset", dir -> {
                        String cur = Gallery.currentPreset(act);
                        int idx = cur != null ? presets.indexOf(cur) : -1;
                        int nextIdx = idx < 0 ? (dir > 0 ? 0 : presets.size() - 1)
                                : Compat.mod(idx + dir, presets.size());
                        Gallery.applyPreset(act, presets.get(nextIdx));
                        scheduleSourcesApply();
                        build();
                        focusTag("wall:preset");
                    });
                    List<String> on = Gallery.sources(act);
                    add(act.getString(R.string.photo_sources), on.isEmpty() ? act.getString(R.string.none_northern_lights_only) : act.getString(R.string.n_on, on.size()), "sources", () -> go("sources"));
                }
                final int mine = Mine.count(act);
                add(act.getString(R.string.wall_your_photos_link),
                        mine > 0 ? act.getString(R.string.n_of_m_on_the_tv, mine, Mine.keep(act)) : act.getString(R.string.from_your_phone),
                        "wall:photos", () -> {
                            if (mine > 0 && keepDrop && drop != null) {
                                confirmPhoto = null;
                                confirmClear = false;
                                photosFromWall = true;
                                go("photos");
                            } else {
                                openDrop();
                            }
                        });
            }
            section(act.getString(R.string.wall_sec_more));
            add(act.getString(R.string.open_screensaver_settings), screensaverSummary(), "wall:saver", () -> {
                saverFrom = "wallpaper";
                go("screensaver");
            });
        } else if (page.equals("screensaver") && !Prefs.saverEnabled(act)) {
            detailTitle(R.string.screensaver_section);
            note.setText(act.getString(R.string.screensaver_note));
            saverScene("off");
        } else if (page.equals("screensaver")) {
            detailTitle(R.string.screensaver_section);
            String mode = Prefs.saver(act);
            boolean blackPhotoConflict = Prefs.on(act, Prefs.BLACK) && !mode.startsWith("aerial");
            note.setText(act.getString(blackPhotoConflict ? R.string.saver_black_note : R.string.screensaver_note));
            section(act.getString(R.string.saver_system_sec));
            add(act.getString(R.string.saver_preview_now), "", "saver:preview", host::startScreensaver);
            boolean canSet = Ambient.canSet(act);
            boolean adbOn = Adb.on(act);
            boolean mine = Ambient.chosen(act);
            if (canSet) {
                add(act.getString(R.string.aura_as_the_screensaver),
                        act.getString(mine ? R.string.on : R.string.off),
                        "saver:use", null, () -> {
                            if (!Ambient.choose(act, !Ambient.chosen(act))) {
                                host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
                            }
                            build();
                            focusTag("saver:use");
                        }, mine);
            } else if (adbOn) {
                add(act.getString(R.string.aura_as_the_screensaver),
                        act.getString(mine ? R.string.on : R.string.off),
                        "saver:use", null, () -> {
                            if (saverBusy) return;
                            saverBusy = true;
                            final boolean want = !Ambient.chosen(act);
                            final android.content.Context app = act.getApplicationContext();
                            new SafeThread(() -> {
                                boolean ok = Ambient.chooseViaAdb(app, want);
                                act.runOnUiThread(() -> {
                                    saverBusy = false;
                                    if (act.isDestroyed()) return;
                                    if (!ok) host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
                                    if (isOpen() && page.equals("screensaver")) {
                                        build();
                                        focusTag("saver:use");
                                    }
                                });
                            }, "saver-adb-use", () -> saverBusy = false).start();
                        }, mine);
            } else {
                final Intent dreamSettings = new Intent(Settings.ACTION_DREAM_SETTINGS);
                final Intent target = Compat.resolvesAllowed(act, dreamSettings) ? dreamSettings : new Intent(Settings.ACTION_SETTINGS);
                add(act.getString(R.string.aura_as_the_screensaver),
                        mine ? act.getString(R.string.saver_on_tv) : act.getString(R.string.choose_it_in_androids_settings),
                        "saver:use", () -> host.open(target, panel));
            }
            if (canSet || adbOn) {
                addCycler(act.getString(R.string.starts_after), Ambient.span(Ambient.startMs(act)), "saver:start", dir -> {
                    final int cur = Ambient.startMs(act);
                    if (Ambient.canSetStart(act)) {
                        int got = Ambient.next(act, true, cur);
                        if (got == cur) host.hud(R.drawable.ic_info, act.getString(R.string.saver_needs_write_settings));
                        build();
                        focusTag("saver:start");
                    } else if (Adb.on(act)) {
                        if (saverBusy) return;
                        saverBusy = true;
                        final android.content.Context app = act.getApplicationContext();
                        new SafeThread(() -> {
                            int got = Ambient.nextViaAdb(app, true, cur);
                            act.runOnUiThread(() -> {
                                saverBusy = false;
                                if (act.isDestroyed()) return;
                                if (got == cur) host.hud(R.drawable.ic_info, act.getString(R.string.saver_needs_write_settings));
                                if (isOpen() && page.equals("screensaver")) {
                                    build();
                                    focusTag("saver:start");
                                }
                            });
                        }, "saver-adb-start", () -> saverBusy = false).start();
                    } else {
                        host.hud(R.drawable.ic_info, act.getString(R.string.saver_needs_write_settings));
                    }
                });
                int off = Ambient.offMs(act);
                String offText = mine && off >= 0 && off < Ambient.startMs(act)
                        ? act.getString(R.string.span_before_the_screensaver, Ambient.span(off))
                        : act.getString(R.string.span_without_use, Ambient.span(off));
                addCycler(act.getString(R.string.tv_turns_off_after), offText, "saver:off", dir -> {
                    final int cur = Ambient.offMs(act);
                    if (Ambient.canSet(act)) {
                        int got = Ambient.next(act, false, cur);
                        if (got == cur) host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
                        build();
                        focusTag("saver:off");
                    } else if (Adb.on(act)) {
                        if (saverBusy) return;
                        saverBusy = true;
                        final android.content.Context app = act.getApplicationContext();
                        new SafeThread(() -> {
                            int got = Ambient.nextViaAdb(app, false, cur);
                            act.runOnUiThread(() -> {
                                saverBusy = false;
                                if (act.isDestroyed()) return;
                                if (got == cur) host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
                                if (isOpen() && page.equals("screensaver")) {
                                    build();
                                    focusTag("saver:off");
                                }
                            });
                        }, "saver-adb-off", () -> saverBusy = false).start();
                    } else {
                        host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
                    }
                });
            }
            saverScene(mode);
            if (mode.equals("auto") && android.os.Build.VERSION.SDK_INT >= 24) {
                boolean in = Prefs.on(act, Prefs.AERIALS_AUTO);
                rowHelp.put(Prefs.AERIALS_AUTO, act.getString(R.string.aerials_use_data));
                add(act.getString(R.string.aerials_in_auto), act.getString(in ? R.string.on : R.string.off), Prefs.AERIALS_AUTO, null, () -> {
                    Prefs.set(act, Prefs.AERIALS_AUTO, !Prefs.on(act, Prefs.AERIALS_AUTO));
                    if (Prefs.on(act, Prefs.AERIALS_AUTO)) host.hud(R.drawable.ic_info, act.getString(R.string.aerials_use_data));
                    host.applied("saver");
                    build();
                    focusTag(Prefs.AERIALS_AUTO);
                }, in);
            }
            boolean aerialActive = android.os.Build.VERSION.SDK_INT >= 24
                    && (Prefs.aerialSaver(act, mode) || Prefs.on(act, Prefs.SCENES) || "aerial".equals(Prefs.tvosWallMode(act)));
            if (aerialActive) {
                final List<String> kinds = java.util.Arrays.asList(Aerials.KINDS);
                int kindIdx = Math.max(0, kinds.indexOf(Aerials.kind(act)));
                addCycler(act.getString(R.string.scenes_up), act.getString(Aerials.KIND_NAMES[kindIdx]), Prefs.SCENE_KIND, dir -> {
                    int cur = Math.max(0, kinds.indexOf(Aerials.kind(act)));
                    String next = kinds.get(Compat.mod(cur + dir, kinds.size()));
                    Prefs.of(act).edit().putString(Prefs.SCENE_KIND, next).apply();
                    host.applied("saver");
                    build();
                    focusTag(Prefs.SCENE_KIND);
                });
            }
            toggle(act.getString(R.string.saver_clock_overlay), Prefs.SAVER_CLOCK, act.getString(R.string.on), act.getString(R.string.off), "saver");
            lockNews();
            if (aerialActive) {
                toggle(act.getString(R.string.aerials_on_metered), Prefs.AERIALS_METERED, act.getString(R.string.on), act.getString(R.string.skipped_photos_show_instead), "saver");
                toggle(act.getString(R.string.aerial_slow), Prefs.AERIAL_SLOW, act.getString(R.string.on), act.getString(R.string.off), "saver");
            }
            if (android.os.Build.VERSION.SDK_INT >= 24) {
                section(act.getString(R.string.saver_music_sec));
                boolean scenesOn = Prefs.on(act, Prefs.SCENES);
                rowHelp.put(Prefs.SCENES, act.getString(R.string.aerials_use_data));
                add(act.getString(R.string.music_scenes), act.getString(scenesOn ? R.string.on : R.string.off), Prefs.SCENES, null, () -> {
                    Prefs.set(act, Prefs.SCENES, !Prefs.on(act, Prefs.SCENES));
                    if (Prefs.on(act, Prefs.SCENES)) host.hud(R.drawable.ic_info, act.getString(R.string.aerials_use_data));
                    host.applied("saver");
                    build();
                    focusTag(Prefs.SCENES);
                }, scenesOn);
                if (scenesOn) {
                    boolean can = BeatGlow.allowed(act);
                    boolean beatOn = Prefs.on(act, Prefs.BEAT);
                    add(act.getString(R.string.beat_glow), !can ? act.getString(R.string.beat_glow_needs)
                            : beatOn ? act.getString(R.string.on) : act.getString(R.string.off), Prefs.BEAT, null, () -> {
                        if (!BeatGlow.allowed(act)) {
                            if (android.os.Build.VERSION.SDK_INT >= 23) {
                                act.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, BEAT_ASK);
                            }
                        } else {
                            Prefs.set(act, Prefs.BEAT, !Prefs.on(act, Prefs.BEAT));
                            host.applied("saver");
                        }
                        build();
                        focusTag(Prefs.BEAT);
                    }, can ? beatOn : null);
                }
            }
        } else if (page.equals("updates")) {
            detailTitle(R.string.updates);
            String mine = Updater.installed(act);
            switch (updateState) {
                case "checking":
                    note.setText(act.getString(R.string.looking_for_a_newer_aura));
                    break;
                case "available":
                case "downloading":
                    if (release != null) {
                        note.setText((installHint != null && !Updater.allowed(act) ? installHint + "\n\n" : "")
                                + act.getString(R.string.aura_version_is_out, release.version) + "\n\n" + release.notes);
                    } else {
                        note.setText(act.getString(R.string.looking_for_a_newer_aura));
                    }
                    break;
                case "error":
                    note.setText(updateNote);
                    break;
                default:
                    // the notes of the version that's on the TV stay here to read after the update too
                    note.setText(act.getString(R.string.you_have_the_latest_aura)
                            + (release != null && release.version.equals(mine) && !release.notes.isEmpty() ? "\n\n" + release.notes : ""));
            }
            add(act.getString(R.string.installed), mine, "u:mine", () -> { });
            if (release != null && (updateState.equals("available") || updateState.equals("downloading"))) {
                add(act.getString(R.string.install_name, release.version), updateState.equals("downloading") ? updateNote
                        : String.format(java.util.Locale.ROOT, "%.1f MB", release.size / 1048576f), "u:install", this::installUpdate);
            }
            if (!updateState.equals("checking") && !updateState.equals("downloading")) add(act.getString(R.string.check_again), "", "u:check", this::checkUpdate);
            if (!updateState.equals("downloading") && !Profiles.kids(act)) add(act.getString(R.string.whats_new), "", "u:new", host::whatsNew);
            // the way round a TV whose installer won't take Aura's own updates (seen on Fire TV)
            final Intent downloader = updateState.equals("error")
                    ? act.getPackageManager().getLaunchIntentForPackage("com.esaba.downloader") : null;
            if (downloader != null) add(act.getString(R.string.open_downloader), act.getString(R.string.type_the_code_4172997), "u:downloader",
                    () -> host.open(downloader.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), panel));
        } else if (page.equals("drop")) {
            detailTitle(R.string.from_your_phone);
            note.setText(act.getString(R.string.point_your_phones_camera_at));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200));
            cl.bottomMargin = Ui.dp(8);
            // the page may have been left open past the phone page's idle time: a card again, with
            // the code the page still serves, rather than nothing to add
            if (dropCard == null) dropCard = dropCard(drop != null ? drop.url() : null);
            if (dropCard.getParent() instanceof ViewGroup) ((ViewGroup) dropCard.getParent()).removeView(dropCard);
            rows.addView(dropCard, cl);
            toggle(act.getString(R.string.only_your_photos), Prefs.MINE_ONLY, act.getString(R.string.on), act.getString(R.string.off), "photos");
            int n = Mine.count(act), keeps = Mine.keep(act);
            if (n > 0) add(act.getString(R.string.your_photos), act.getString(R.string.n_of_m_on_the_tv, n, keeps), "photos", () -> {
                confirmPhoto = null;
                confirmClear = false;
                go("photos");
            });
            // how many the TV keeps before the phone page says it's full: as far as its storage allows
            addCycler(act.getString(R.string.keep_up_to), act.getResources().getQuantityString(R.plurals.n_photos, keeps, keeps), "keep", dir -> {
                int ceiling = Mine.keepCeiling(act), cur = Mine.keep(act);
                java.util.List<Integer> allowed = new java.util.ArrayList<>();
                for (int choice : Mine.KEEP_CHOICES) if (choice <= ceiling) allowed.add(choice);
                if (allowed.isEmpty()) allowed.add(Mine.KEEP_CHOICES[0]);
                int idx = allowed.indexOf(cur);
                int next = allowed.get(idx < 0 ? 0 : Compat.mod(idx + dir, allowed.size()));
                Mine.setKeep(act, next);
                build();
                focusTag("keep");
            });
            String dropUrl = drop != null ? drop.url() : null;
            add(act.getString(R.string.open_companion_web),
                    dropUrl != null ? act.getString(R.string.ready) : act.getString(R.string.not_connected_2),
                    "drop:companion", () -> {
                        String u = drop != null ? drop.url() : null;
                        host.hud(R.drawable.ic_phone, u != null
                                ? u.replaceFirst("^http://", "") + "/layout"
                                : act.getString(R.string.open_companion_web_sub));
                    });
            TextView companionHint = Ui.text(act, 11.5f, Ui.regular, 0x99FFFFFF);
            companionHint.setSingleLine(false);
            companionHint.setMaxLines(3);
            companionHint.setLineSpacing(Ui.dpf(2), 1f);
            companionHint.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), 0);
            companionHint.setText(act.getString(R.string.open_companion_web_sub));
            rows.addView(companionHint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (page.equals("photos")) {
            detailTitle(R.string.your_photos);
            note.setText(act.getString(R.string.everything_sent_from_your_phone));
            org.json.JSONArray list = Mine.list(act);
            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject o = list.optJSONObject(i);
                final String id = o.optString("id");
                add(o.optString("title") + (o.optBoolean("gif") ? "  ·  " + act.getString(R.string.gif) : ""), id.equals(confirmPhoto) ? act.getString(R.string.press_ok_again) : act.getString(R.string.remove),
                        "p:" + id, thumbs.get(id), () -> {
                            if (!id.equals(confirmPhoto)) {
                                confirmPhoto = id;
                                build();
                                return;
                            }
                            confirmPhoto = null;
                            thumbs.remove(id);
                            Mine.remove(act, id);
                            host.applied("photos");
                            build();
                            if (Mine.count(act) == 0) back();
                            else if (act.getCurrentFocus() == null || act.getCurrentFocus().getParent() != rows) go("photos");
                        });
            }
            if (list.length() > 1) add(act.getString(R.string.remove_all), confirmClear ? act.getString(R.string.press_ok_again) : act.getResources().getQuantityString(R.plurals.n_photos, list.length(), list.length()), "clear", () -> {
                if (!confirmClear) {
                    confirmClear = true;
                    build();
                    return;
                }
                confirmClear = false;
                thumbs.clear();
                Mine.clear(act);
                host.applied("photos");
                back();
            });
        } else if (page.equals("picks")) {
            buildPicks();
        } else if (page.equals("genres")) {
            detailTitle(R.string.genres);
            note.setText(act.getString(R.string.picks_come_from_any_of));
            java.util.Set<String> g = Picks.genres(act);
            add(act.getString(R.string.any_genre), g.isEmpty() ? act.getString(R.string.on) : "", "g:any", () -> {
                Picks.setGenres(act, new java.util.HashSet<>());
                tasteChanged();
            });
            for (Picks.Genre x : Picks.GENRES) {
                boolean on = g.contains(x.id);
                add(act.getString(x.name), on ? act.getString(R.string.on) : act.getString(R.string.off), "g:" + x.id, null, () -> {
                    java.util.Set<String> now = Picks.genres(act);
                    if (!now.remove(x.id)) now.add(x.id);
                    Picks.setGenres(act, now);
                    tasteChanged();
                }, on);
            }
        } else if (page.equals("pair")) {
            detailTitle(R.string.wireless_debugging);
            note.setText(act.getString(R.string.in_developer_options_switch_on));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
            add(act.getString(R.string.developer_options), "", "pair:dev", () -> host.open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), panel));
        } else if (page.equals("backup")) {
            detailTitle(R.string.your_setup);
            note.setText(act.getString(R.string.save_your_profiles_app_order));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
        } else if (page.equals("trouble")) {
            detailTitle(R.string.problem_reports);
            boolean any = false;
            for (Trouble.Item i : troubles) any |= i.problem;
            note.setText((any ? "" : act.getString(R.string.nothing_has_gone_wrong) + "\n\n") + act.getString(R.string.when_something_goes_wrong_aura));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
            // the problems themselves, the same one once: OK says the error; the whole of it is on the phone
            int shown = 0;
            for (Trouble.Item i : troubles) {
                if (!i.problem || shown == 6) continue;
                String said = i.first().length() > 110 ? i.first().substring(0, 109) + "…" : i.first();
                add(Trouble.title(act, i), i.seen(), "trouble:" + shown++, () -> host.hud(R.drawable.ic_info, said.isEmpty() ? i.kind : said));
            }
            if (!troubles.isEmpty()) add(act.getString(R.string.clear_them), confirmClearTrouble ? act.getString(R.string.press_ok_again) : "", "trouble:clear", () -> {
                if (!confirmClearTrouble) {
                    confirmClearTrouble = true;
                    build();
                    focusTag("trouble:clear");
                    return;
                }
                confirmClearTrouble = false;
                troubles = new java.util.ArrayList<>();
                final int gen = ++troubleGen;
                final android.content.Context app = act.getApplicationContext();
                build();
                new SafeThread(() -> {
                    Trouble.clear(app);
                    act.runOnUiThread(() -> {
                        if (act.isDestroyed() || !isOpen() || gen != troubleGen) return;
                        host.hud(R.drawable.ic_check, act.getString(R.string.problem_reports_cleared));
                        if (page.equals("trouble")) build();
                    });
                }, "trouble-clear").start();
            });
        } else if (page.equals("art")) {
            detailTitle(artLabel);
            note.setText(act.getString(R.string.your_own_picture_for_its));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
            if (Art.has(act, artPkg)) add(act.getString(R.string.use_the_apps_own), "", "art:reset", () -> {
                Art.remove(act, artPkg);
                host.hud(R.drawable.ic_check, act.getString(R.string.name_has_its_own_art_again, artLabel));
                host.applied("art");
                build();
            });
        } else if (page.equals("sources")) {
            detailTitle(R.string.photo_sources);
            note.setText(act.getString(R.string.where_the_walls_photographs_come));
            toggle("Windows Spotlight", Prefs.SRC_SPOTLIGHT, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle("Bing", Prefs.SRC_BING, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle("Wikimedia Commons", Prefs.SRC_WIKIMEDIA, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle(act.getString(R.string.wallhaven_nature), Prefs.SRC_WALLHAVEN, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle(act.getString(R.string.src_museum), Prefs.SRC_MUSEUM, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle(act.getString(R.string.src_nasa), Prefs.SRC_NASA, act.getString(R.string.on), act.getString(R.string.off), "sources");
            toggle(act.getString(R.string.src_earthview), Prefs.SRC_EARTHVIEW, act.getString(R.string.on), act.getString(R.string.off), "sources");
            if (Gallery.tmdb(act)) {
                toggle(act.getString(R.string.src_movies), Prefs.SRC_MOVIES, act.getString(R.string.on), act.getString(R.string.off), "sources");
                toggle(act.getString(R.string.src_anime), Prefs.SRC_ANIME, act.getString(R.string.on), act.getString(R.string.off), "sources");
                // more scenes and title logos for films and anime from fanart.tv, with your own free key
                add(act.getString(R.string.fanart_key), act.getString(Gallery.fanartKey(act).isEmpty()
                        ? R.string.fanart_key_optional : R.string.saved_send_a_new_one), "src:fanart", this::openFanartDrop);
            }
            if (Gallery.unsplashKey(act).isEmpty()) {
                add("Unsplash", act.getString(R.string.needs_a_key_send_it), "src:unsplash", this::openUnsplashDrop);
            } else {
                toggle("Unsplash", Prefs.SRC_UNSPLASH, act.getString(R.string.on), act.getString(R.string.off), "sources");
                add(act.getString(R.string.unsplash_key), act.getString(R.string.saved_send_a_new_one), "src:key", this::openUnsplashDrop);
            }
        } else if (page.equals("unsplashphone")) {
            detailTitle(R.string.unsplash_key);
            note.setText(act.getString(R.string.scan_the_code_then_paste));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
        } else if (page.equals("fanartphone")) {
            detailTitle(R.string.fanart_key);
            note.setText(act.getString(R.string.scan_the_code_then_paste_fanart));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
        } else if (page.equals("tmdbphone")) {
            detailTitle(R.string.tmdb_key);
            note.setText(act.getString(R.string.scan_the_code_then_paste_2));
            if (keyCard != null) rows.addView(keyCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
        } else if (page.equals("tmdbauth")) {
            detailTitle(R.string.tmdb_account);
            note.setText(act.getString(R.string.scan_the_code_sign_in));
            if (authCard != null) rows.addView(authCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(200)));
        } else if (page.equals("cats")) {
            detailTitle(R.string.categories);
            note.setText(act.getString(R.string.categories_note));
            if (!Prefs.tvos(act) && !Profiles.kids(act)) {
                String curMode = Prefs.homeTabs(act);
                int idx = java.util.Arrays.asList(Prefs.HOME_TAB_MODES).indexOf(curMode);
                if (idx < 0) idx = 0;
                final int curIdx = idx;
                Runnable stepTabs = () -> {
                    int next = (curIdx + 1) % Prefs.HOME_TAB_MODES.length;
                    Prefs.setHomeTabs(act, Prefs.HOME_TAB_MODES[next]);
                    host.applied("home_tabs");
                    build();
                    focusTag("cat:home_tabs");
                };
                add(act.getString(R.string.home_tabs_setting), act.getString(Prefs.HOME_TAB_LABELS[curIdx]), "cat:home_tabs", stepTabs);
                steppers.put("cat:home_tabs", dir -> {
                    int next = Compat.mod(curIdx + dir, Prefs.HOME_TAB_MODES.length);
                    Prefs.setHomeTabs(act, Prefs.HOME_TAB_MODES[next]);
                    host.applied("home_tabs");
                    build();
                    focusTag("cat:home_tabs");
                });
            }
            for (Categories.Cat k : Categories.all(act)) {
                final String id = k.id;
                add(Categories.name(act, k), k.hidden ? act.getString(R.string.hidden) : catEmpty(k) ? act.getString(R.string.empty_not_shown) : act.getString(Categories.sortName(k.sort)), "cat:" + id, () -> {
                    catId = id;
                    confirmCatDelete = false;
                    go("cat");
                });
            }
        } else if (page.equals("cat")) {
            buildCategory();
        } else if (page.equals("debloat")) {
            buildDebloat();
        } else if (page.equals("role") && !Profiles.kids(act)) {
            buildHomeTest();
        } else if (page.equals("tv")) {
            buildTv();
        } else if (page.equals("a11y")) {
            // A large text or high contrast change must reach the rail as soon as we go Back.
            if (categories != null) {
                categories.releasePreview();
                panel.removeView(categories);
                categories = null;
                stylePreview = null;
            }
            detailTitle(R.string.accessibility_section);
            note.setText(act.getString(R.string.accessibility_preset_sub));
            boolean presetOn = Prefs.accessibilityPresetOn(act);
            add(act.getString(R.string.accessibility_preset), act.getString(presetOn ? R.string.on : R.string.off), "a11y_preset", null, () -> {
                Prefs.setAccessibilityPreset(act, !Prefs.accessibilityPresetOn(act));
                host.applied("a11y");
                build();
                focusTag("a11y_preset");
            }, presetOn);
            toggle(act.getString(R.string.large_text), Prefs.LARGE_TEXT, act.getString(R.string.on), act.getString(R.string.off), "a11y");
            toggle(act.getString(R.string.high_contrast), Prefs.HIGH_CONTRAST, act.getString(R.string.on), act.getString(R.string.off), "a11y");
            toggle(act.getString(R.string.reduce_motion), Prefs.REDUCE_MOTION, act.getString(R.string.on), act.getString(R.string.off), "a11y");
        } else if (page.equals("actions")) {
            detailTitle(R.string.quick_actions);
            note.setText(act.getString(R.string.quick_actions_sub));
            boolean gm = QuickActions.gameModeOn(act);
            add(act.getString(R.string.game_mode), act.getString(gm ? R.string.on : R.string.off), "gamemode", null, () -> {
                boolean on = QuickActions.toggleGameMode(act);
                host.applied("actions");
                host.hud(R.drawable.ic_console, act.getString(on ? R.string.game_mode_on : R.string.game_mode_off));
                build();
                focusTag("gamemode");
            }, gm);
            for (final QuickActions.Action a : QuickActions.all(act)) {
                final String tag = "qa:" + a.id;
                rowHelp.put(tag, a.target.isEmpty()
                        ? act.getString(R.string.quick_actions_sub)
                        : actionKindLabel(a.kind) + " · " + a.target);
                add(a.name, actionSummary(a), tag, () -> {
                    if (QuickActions.KIND_WOL.equals(a.kind)) {
                        host.hud(R.drawable.ic_bolt, act.getString(R.string.wol_waking, a.name));
                    }
                    QuickActions.trigger(act, a, (ok, msg) -> {
                        host.hud(ok ? R.drawable.ic_check : R.drawable.ic_info, msg != null && !msg.isEmpty() ? msg : a.name);
                        if (QuickActions.KIND_GAME.equals(a.kind)) {
                            host.applied("actions");
                            if (isOpen() && page.equals("actions")) {
                                build();
                                focusTag(tag);
                            }
                        }
                    });
                });
            }
            add(act.getString(R.string.open_companion_web), "", "companion_actions", () -> go("drop"));
        } else if (page.equals("bedtime")) {
            detailTitle(R.string.bedtime_schedule);
            note.setText(act.getString(R.string.bedtime_schedule_sub));
            Bedtime.Config cfg = Bedtime.load(act);
            add(act.getString(R.string.bedtime_enabled), act.getString(cfg.enabled ? R.string.on : R.string.off), "bt_on", null, () -> {
                Bedtime.Config c = Bedtime.load(act);
                c.enabled = !c.enabled;
                Bedtime.save(act, c);
                if (c.enabled) Power.offerWarnings(act);
                host.applied("schedule");
                build();
                focusTag("bt_on");
            }, cfg.enabled);
            addCycler(act.getString(R.string.bedtime_time), Bedtime.formatTime(act, cfg.hour, cfg.minute), "bt_time", dir -> {
                Bedtime.Config c = Bedtime.load(act);
                int total = Compat.mod(c.hour * 60 + c.minute + dir * 30, 24 * 60);
                c.hour = total / 60;
                c.minute = total % 60;
                Bedtime.save(act, c);
                host.applied("schedule");
                build();
                focusTag("bt_time");
            });
            String daysVal = cfg.daysMask == 0x7F ? act.getString(R.string.bedtime_days_every)
                    : cfg.daysMask == 0x1F ? act.getString(R.string.bedtime_days_weeknights)
                    : cfg.daysMask == 0x60 ? act.getString(R.string.bedtime_days_weekends)
                    : Integer.bitCount(cfg.daysMask) + "/7";
            addCycler(act.getString(R.string.bedtime_days), daysVal, "bt_days", dir -> {
                final int[] masks = {0x7F, 0x1F, 0x60};
                Bedtime.Config c = Bedtime.load(act);
                int curIdx = c.daysMask == 0x7F ? 0 : c.daysMask == 0x1F ? 1 : c.daysMask == 0x60 ? 2 : -1;
                int nextIdx = curIdx < 0 ? (dir > 0 ? 0 : masks.length - 1) : Compat.mod(curIdx + dir, masks.length);
                c.daysMask = masks[nextIdx];
                Bedtime.save(act, c);
                host.applied("schedule");
                build();
                focusTag("bt_days");
            });
            int actRes = Bedtime.ACT_KIDS.equals(cfg.action) ? R.string.bedtime_act_kids
                    : Bedtime.ACT_BOTH.equals(cfg.action) ? R.string.bedtime_act_both
                    : R.string.bedtime_act_sleep;
            addCycler(act.getString(R.string.bedtime_action), act.getString(actRes), "bt_action", dir -> {
                final String[] acts = {Bedtime.ACT_SLEEP, Bedtime.ACT_KIDS, Bedtime.ACT_BOTH};
                Bedtime.Config c = Bedtime.load(act);
                int curIdx = Math.max(0, java.util.Arrays.asList(acts).indexOf(c.action));
                c.action = acts[Compat.mod(curIdx + dir, acts.length)];
                Bedtime.save(act, c);
                host.applied("schedule");
                build();
                focusTag("bt_action");
            });
            String wakeVal = cfg.wakeEnabled
                    ? Bedtime.formatTime(act, cfg.wakeHour, cfg.wakeMinute)
                    : act.getString(R.string.bedtime_wake_off);
            addCycler(act.getString(R.string.bedtime_wake_time), wakeVal, "bt_wake", dir -> {
                final int[] wakeHours = {-1, 6, 7, 8, 9};
                Bedtime.Config c = Bedtime.load(act);
                int curIdx = !c.wakeEnabled ? 0
                        : c.wakeHour < 6 ? (dir > 0 ? 0 : 1)
                        : c.wakeHour <= 9 ? (c.wakeHour - 5)
                        : (dir > 0 ? 4 : 0);
                int nextH = wakeHours[Compat.mod(curIdx + dir, wakeHours.length)];
                if (nextH < 0) {
                    c.wakeEnabled = false;
                } else {
                    c.wakeEnabled = true;
                    c.wakeHour = nextH;
                    c.wakeMinute = 0;
                }
                Bedtime.save(act, c);
                host.applied("schedule");
                build();
                focusTag("bt_wake");
            });
            add(act.getString(R.string.open_companion_web), "", "bt_phone", () -> go("drop"));
        } else if (page.equals("keys")) {
            buildKeys();
        } else if (page.equals("companion") && !AuraLink.available) {
            detailTitle(R.string.aura_companion);
            note.setText(act.getString(R.string.companion_coming_soon));
            // one quiet row, so the page has something to hold focus
            add(act.getString(R.string.aura_companion), act.getString(R.string.coming_soon), "comp:soon", () -> { });
        } else if (page.equals("companion")) {
            detailTitle(R.string.aura_companion);
            note.setText(act.getString(R.string.companion_note));
            boolean on = AuraLink.isEnabled(act);
            add(act.getString(R.string.aura_companion),
                    on ? act.getString(R.string.companion_on_code, AuraLink.formattedPairCode(act)) : act.getString(R.string.off),
                    Prefs.COMPANION, null, () -> {
                        AuraLink.setEnabled(act, !AuraLink.isEnabled(act));
                        host.applied("companion");
                        build();
                        focusTag(Prefs.COMPANION);
                    }, on);
            if (on) {
                add(act.getString(R.string.companion_new_code), AuraLink.formattedPairCode(act), "comp:code", () -> {
                    AuraLink.resetPairCode(act);
                    build();
                    focusTag("comp:code");
                });
                int peers = AuraLink.pairedCount(act);
                if (peers > 0) {
                    add(act.getString(R.string.companion_unpair_all), String.valueOf(peers), "comp:unpair", () -> {
                        AuraLink.unpairAll(act);
                        host.hud(R.drawable.ic_check, act.getString(R.string.companion_unpaired));
                        build();
                    });
                }
            }
            addNightGlass("comp:night");
        } else if (atRoot() && group == Group.TV) {
            boolean kids = Profiles.kids(act);
            boolean setupDone = !kids && Adb.on(act);
            if (!kids && !setupDone) addSetupCard();
            if (!kids) {
                HomeRole.Route route = HomeRole.route(act);
                add(act.getString(R.string.home_button), homeStatus(route), "role", () -> {
                    HomeRole.Route current = HomeRole.route(act);
                    if (current == HomeRole.Route.EXTERNAL) go("tv");
                    else if (current == HomeRole.Route.APP && !HomeRole.setupOwnsHome(act) && !HomeKeys.wanted(act)) requestHome();
                    else go("role");
                });
            }
            if (setupDone) {
                add(act.getString(R.string.set_up_on_this_tv),
                        act.getString(Adb.unguarded(act) ? R.string.connected_open_to_your_wi : R.string.setup_card_done_pill),
                        "tv", () -> go("tv"));
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) add(act.getString(R.string.block_ads), Shield.on(act) ? act.getString(R.string.on_value, Shield.name(act)) : act.getString(R.string.off), "shield", () -> go("shield"));
            add(act.getString(R.string.screensaver_section), screensaverSummary(), "screensaver", () -> go("screensaver"));
            add(act.getString(R.string.android_settings), "", "android", () -> host.open(new Intent(Settings.ACTION_SETTINGS), panel));
        } else if (atRoot() && group == Group.PERSONAL) {
            add(act.getString(R.string.profile), Profiles.name(act), "profiles", host::whoIsWatching);
            toggle(act.getString(R.string.weather), Prefs.WEATHER, act.getString(R.string.on), act.getString(R.string.off), "weather");
            Weather.Now w = Weather.visible(act);
            boolean manual = Prefs.device(act).getBoolean("geo_manual", false);
            String place = w != null && !w.city.isEmpty() ? w.city : act.getString(R.string.not_found_yet);
            add(act.getString(R.string.weather_city), manual ? place : act.getString(R.string.auto_value, place), "city", this::askCity);
            // Auto by the TV's country, or set: OK / Left / Right steps round the three
            String u = Weather.unit(act);
            addCycler(act.getString(R.string.temperature), u.equals("c") ? act.getString(R.string.celsius_c) : u.equals("f") ? act.getString(R.string.fahrenheit_f)
                    : act.getString(R.string.auto_value, Weather.fahrenheit(act) ? "°F" : "°C"), "wx:unit", dir -> {
                int cur = Math.max(0, java.util.Arrays.asList(Weather.UNITS).indexOf(Weather.unit(act)));
                String next = Weather.UNITS[Compat.mod(cur + dir, Weather.UNITS.length)];
                Prefs.device(act).edit().putString(Weather.UNIT, next).apply();
                // fetched again in the new unit straight away (temperatures and wind alike)
                host.applied("weather");
                build();
                focusTag("wx:unit");
            });
            if (manual) add(act.getString(R.string.use_my_connections_city), "", "auto", () -> {
                Prefs.device(act).edit().putBoolean("geo_manual", false).putLong("geo_at", 0).putLong("wx_at", 0).apply();
                host.applied("weather");
                build();
            });
        } else if (atRoot() && group == Group.AURA) {
            add(act.getString(R.string.your_setup), act.getString(R.string.save_to_your_phone_or), "backup", this::openBackup);
            int problems = Trouble.count(act);
            add(act.getString(R.string.problem_reports), problems == 0 ? act.getString(R.string.none_lately) : act.getResources().getQuantityString(R.plurals.n_notes_read_on_your_phone, problems, problems),
                    "trouble", this::openTrouble);
            String waiting = Updater.pending(act);
            add(act.getString(R.string.updates), waiting != null ? act.getString(R.string.aura_version_is_ready, waiting) : act.getString(R.string.version_name, Updater.installed(act)), "updates", () -> {
                // opening it counts as seen: the red dots go
                Updater.seen(act);
                host.applied("update");
                go("updates");
                checkUpdate();
            });
            if (Updater.unseen(act)) {
                View rowView = rows.getChildAt(rows.getChildCount() - 1);
                if (rowView instanceof ViewGroup && ((ViewGroup) rowView).getChildCount() > 0) {
                    View inner = ((ViewGroup) rowView).getChildAt(0);
                    if (inner instanceof LinearLayout) {
                        LinearLayout r = (LinearLayout) inner;
                        View dot = HomeActivity.redDot(act);
                        dot.setVisibility(View.VISIBLE);
                        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(Ui.dp(7), Ui.dp(7));
                        dl.leftMargin = Ui.dp(7);
                        int at = Math.max(0, r.getChildCount() - 1);
                        r.addView(dot, at, dl);
                    }
                }
            }
            section(act.getString(R.string.settings_manage));
            add(act.getString(R.string.remove_aura), confirmRemove ? act.getString(R.string.press_ok_again) : act.getString(R.string.puts_the_tv_back_first), "remove", this::removeAura);
        } else {
            // Unknown legacy links must remain navigable, including on a Kids profile.
            page = "";
            entry = null;
            group = Group.HOME;
            build();
            return;
        }
        if (!samePage) {
            scroll.scrollTo(0, 0);
        } else if (keep != null) {
            if (focusTag(keep)) {
                View restored = rows.getFocusedChild();
                if (sy > 0) scroll.post(() -> {
                    if (restored == rows.getFocusedChild()) scroll.scrollTo(0, sy);
                });
            } else if (isOpen()) {
                focusNearest(keepIndex);
            }
        }
    }

    private static final int[][] NIGHT_PRESETS = {{0, 0}, {25, 50}, {45, 76}, {65, 95}};
    private static final int[] NIGHT_NAMES = {R.string.night_glass_off, R.string.night_glass_evening,
            R.string.night_glass_cinema, R.string.night_glass_late};

    /** Night Glass preset cycler: Off -> Evening (25%/4600K) -> Cinema (45%/3600K) -> Late night (65%/2900K). */
    private void shortcutOption(String id, String label, String selected) {
        add(label, id.equals(selected) ? "✓" : "", "dest:" + id, () -> {
            HomeShortcut.set(act, id, label);
            host.applied(HomeShortcut.KEY);
            go("", HomeShortcut.KEY);
        });
    }

    private void addNightGlass(final String tag) {
        int dim = NightGlass.dim(act);
        boolean active = NightGlass.active(act);
        final int curIdx = !active ? 0 : dim <= 35 ? 1 : dim <= 55 ? 2 : 3;
        String val = !active ? act.getString(R.string.off)
                : act.getString(NIGHT_NAMES[curIdx]) + " · " + act.getString(R.string.night_glass_value, dim, NightGlass.kelvin(act));
        addCycler(act.getString(R.string.night_glass), val, tag, dir -> {
            int nextIdx = Compat.mod(curIdx + dir, NIGHT_PRESETS.length);
            NightGlass.set(act, NIGHT_PRESETS[nextIdx][0], NIGHT_PRESETS[nextIdx][1]);
            build();
            focusTag(tag);
        });
    }

    private void addCycler(String label, String value, String tag, Stepper stepper) {
        steppers.put(tag, stepper);
        add(label, value, tag, () -> stepper.step(1));
    }

    private int tileIndex() {
        if (tileDraft >= 0) return tileDraft;
        return Math.max(0, java.util.Arrays.asList(Prefs.TILE_STYLES).indexOf(Prefs.tileStyle(act)));
    }

    private String tileLabel() {
        int index = tileIndex();
        return act.getString(Prefs.TILE_NAMES[index]);
    }

    /** A draft has no effect on the grid, preferences, artwork cache or the switcher. */
    private void previewTiles(int direction) {
        tileDraft = Compat.mod(tileIndex() + direction, Prefs.TILE_STYLES.length);
        previewOwner = Profiles.current(act);
        showTileChoice();
    }

    private void showTileChoice() {
        View tile = rows.findViewWithTag("tiles");
        if (tile == null) return;
        TextView value = (TextView) tile.findViewWithTag("value");
        String label = tileLabel();
        value.setText(label);
        tile.setContentDescription(act.getString(R.string.tiles) + ", " + label);
        if (tile.isFocused()) {
            categories.preview(tileIndex(), host);
            help.setText(tileDraft < 0 ? R.string.settings_try_tiles : R.string.settings_apply_tiles);
        }
    }

    private void chooseTiles() {
        if (tileDraft < 0) {
            previewTiles(1);
            return;
        }
        String style = Prefs.TILE_STYLES[tileDraft];
        boolean changed = Profiles.current(act).equals(previewOwner) && !style.equals(Prefs.tileStyle(act));
        clearTileDraft();
        if (changed) {
            Prefs.of(act).edit().putString(Prefs.TILE_STYLE, style).apply();
            host.applied("tiles");
        }
        showTileChoice();
        focusTag("tiles");
    }

    private void clearTileDraft() {
        tileDraft = -1;
        previewOwner = null;
    }

    private void cancelTilePreview() {
        if (tileDraft < 0) return;
        clearTileDraft();
        showTileChoice();
    }

    // ---- tonight's pick -------------------------------------------------------------------------

    private boolean picksBusy, picksAgain, confirmSignOut, sourcesPending;
    private View keyCard, authCard;
    private String authToken;
    private final Runnable picksLater = this::refreshPicks;
    private final Runnable sourcesLater = this::applySourcesLater;

    private void applySourcesLater() {
        if (!sourcesPending) return;
        sourcesPending = false;
        host.applied("sources");
    }

    private void scheduleSourcesApply() {
        sourcesPending = true;
        rows.removeCallbacks(sourcesLater);
        rows.postDelayed(sourcesLater, 900);
    }

    private void flushSourcesApply() {
        if (!sourcesPending) return;
        sourcesPending = false;
        rows.removeCallbacks(sourcesLater);
        host.applied("sources");
    }

    /** Where picks come from, what kind, which genres, how good, how new: OK on each changes it. */
    private void buildPicks() {
        detailTitle(R.string.tonights_pick);
        boolean tmdb = Picks.tmdb(act), on = Prefs.on(act, Prefs.PICKS);
        note.setText(tmdb ? act.getString(R.string.films_and_shows_from_tmdb)
                : act.getString(R.string.top_rated_shows_from_tvmaze));
        add(act.getString(R.string.tonights_pick), on ? act.getString(R.string.on) : act.getString(R.string.off), Prefs.PICKS, null, () -> {
            Prefs.set(act, Prefs.PICKS, !Prefs.on(act, Prefs.PICKS));
            host.applied("picks");
            build();
        }, on);
        if (on) {
            String src = Picks.source(act);
            if (tmdb) {
                addCycler(act.getString(R.string.from), act.getString(Picks.SOURCE_NAMES[java.util.Arrays.asList(Picks.SOURCES).indexOf(src)]), "pk:src", dir -> {
                    List<String> can = new java.util.ArrayList<>(java.util.Arrays.asList("top", "trending"));
                    if (Picks.signedIn(act)) can.add("watchlist");
                    int cur = Math.max(0, can.indexOf(Picks.source(act)));
                    Prefs.device(act).edit().putString(Picks.SOURCE, can.get(Compat.mod(cur + dir, can.size()))).apply();
                    tasteChanged();
                });
                final int k = Math.max(0, java.util.Arrays.asList(Picks.KINDS).indexOf(Picks.kind(act)));
                addCycler(act.getString(R.string.films_or_shows), act.getString(Picks.KIND_NAMES[k]), "pk:kind", dir -> {
                    Prefs.device(act).edit().putString(Picks.KIND, Picks.KINDS[Compat.mod(k + dir, Picks.KINDS.length)]).apply();
                    tasteChanged();
                });
            }
            // your watchlist is yours as it is: no filters on it
            if (!src.equals("watchlist")) {
                add(act.getString(R.string.genres), Picks.genreSummary(act), "pk:genres", () -> go("genres"));
                // trending is what's popular this week, whatever it's rated
                if (src.equals("top")) {
                    final float r = Picks.rating(act);
                    addCycler(act.getString(R.string.rated_at_least), String.format(java.util.Locale.getDefault(), "★ %.1f", r), "pk:rating", dir -> {
                        int at = 0;
                        for (int i = 0; i < Picks.RATINGS.length; i++) if (Math.abs(Picks.RATINGS[i] - r) < 0.01f) at = i;
                        Prefs.device(act).edit().putFloat(Picks.RATING, Picks.RATINGS[Compat.mod(at + dir, Picks.RATINGS.length)]).apply();
                        tasteChanged();
                    });
                }
                final int e = Math.max(0, java.util.Arrays.asList(Picks.ERAS).indexOf(Picks.era(act)));
                addCycler(act.getString(R.string.years), act.getString(Picks.ERA_NAMES[e]), "pk:era", dir -> {
                    Prefs.device(act).edit().putString(Picks.ERA, Picks.ERAS[Compat.mod(e + dir, Picks.ERAS.length)]).apply();
                    tasteChanged();
                });
                if (tmdb && src.equals("top")) {
                    boolean myApps = Picks.myApps(act);
                    add(act.getString(R.string.only_whats_on_my_apps), myApps ? act.getString(R.string.on) : act.getString(R.string.off), "pk:apps", null, () -> {
                        Prefs.device(act).edit().putBoolean(Picks.MY_APPS, !Picks.myApps(act)).apply();
                        tasteChanged();
                    }, myApps);
                }
            }
            int n = Picks.count(act);
            add(act.getString(R.string.find_new_picks), picksBusy ? act.getString(R.string.finding) : n == 0 ? act.getString(R.string.none_match_try_fewer_limits) : n > 0 ? act.getString(R.string.n_ready, n) : "",
                    "pk:now", this::refreshPicks);
        }
        add(act.getString(R.string.tmdb_key), tmdb ? act.getString(R.string.set_ok_to_change) : act.getString(R.string.optional_free_at_themoviedb_org), "pk:key", this::askTmdb);
        add(act.getString(R.string.paste_the_key_from_your), "", "pk:phone", this::openKeyDrop);
        if (tmdb) {
            add(act.getString(R.string.tmdb_account), !Picks.signedIn(act) ? act.getString(R.string.sign_in_for_your_watchlist)
                    : confirmSignOut ? act.getString(R.string.press_ok_again_to_sign) : act.getString(R.string.signed_in_as, Picks.user(act)), "pk:auth", () -> {
                if (!Picks.signedIn(act)) {
                    signIn();
                    return;
                }
                if (!confirmSignOut) {
                    confirmSignOut = true;
                    build();
                    return;
                }
                confirmSignOut = false;
                Picks.signOut(act);
                host.hud(R.drawable.ic_check, act.getString(R.string.signed_out_of_tmdb));
                tasteChanged();
            });
        }
    }

    /** A change of taste: the pool is made again a moment after the last change, not after each press. */
    private void tasteChanged() {
        rows.removeCallbacks(picksLater);
        rows.postDelayed(picksLater, 1200);
        build();
    }

    /** The pool made again now, off the main thread; then the home screen and Control Center follow. */
    private void refreshPicks() {
        rows.removeCallbacks(picksLater);
        if (picksBusy) {
            picksAgain = true;
            return;
        }
        picksBusy = true;
        if (isOpen()) build();
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            boolean ok;
            try {
                ok = Picks.refresh(app, true);
            } catch (Exception e) {
                ok = false;
            }
            final boolean done = ok;
            act.runOnUiThread(() -> {
                picksBusy = false;
                if (act.isDestroyed()) return;
                if (picksAgain) {
                    picksAgain = false;
                    refreshPicks();
                    return;
                }
                host.applied("picks");
                int n = Picks.count(act);
                host.hud(done && n > 0 ? R.drawable.ic_check : R.drawable.ic_info, !done
                        ? act.getString(R.string.couldnt_reach_try_again, Picks.tmdb(act) ? "TMDB" : "TVmaze")
                        : n == 0 ? act.getString(R.string.nothing_matches_all_that_try) : act.getResources().getQuantityString(R.plurals.n_picks_to_your_taste, n, n));
                if (isOpen() && (page.equals("picks") || page.equals("genres"))) build();
            });
        }, "picks").start();
    }

    private void askTmdb() {
        inputReturnTag = focusedTag() != null ? focusedTag() : "pk:key";
        inputFor = "tmdb";
        city.setImeOptions(EditorInfo.IME_ACTION_DONE);
        city.setHint(act.getString(R.string.your_tmdb_api_key_then));
        city.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        city.setText(Picks.key(act));
        city.selectAll();
        city.setVisibility(View.VISIBLE);
        city.requestFocus();
        keyboardFor(city);
    }

    /** A key typed here or pasted on the phone: checked with TMDB before it's kept. */
    private void setTmdbKey(String key) {
        hideKeyboard();
        city.setVisibility(View.GONE);
        String k = key.replaceAll("\\s+", "");
        if (k.isEmpty() || k.equals(Picks.key(act))) {
            if (k.isEmpty() && Picks.tmdb(act)) {
                Picks.setKey(act, "");
                host.hud(R.drawable.ic_check, act.getString(R.string.tmdb_key_removed_shows_from));
                host.applied("sources");
                tasteChanged();
            } else {
                build();
            }
            focusReturn("pk:key");
            return;
        }
        host.hud(R.drawable.ic_info, act.getString(R.string.checking_the_key_with_tmdb));
        new SafeThread(() -> {
            boolean ok = Picks.check(k);
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen()) return;
                if (!ok) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.tmdb_didnt_accept_that_key));
                    build();
                    focusReturn("pk:key");
                    return;
                }
                Picks.setKey(act, k);
                host.hud(R.drawable.ic_check, act.getString(R.string.tmdb_key_works_films_trending));
                host.applied("sources");
                if (page.equals("tmdbphone")) {
                    stopDrop();
                    go("picks", "pk:key");
                    tasteChanged();
                    return;
                }
                tasteChanged();
                focusReturn("pk:key");
            });
        }, "tmdb-check").start();
    }

    /** The phone's page for an Unsplash key, behind a QR code: the key goes straight to the TV, no typing. */
    private void openUnsplashDrop() {
        keepDrop = false;
        stopDrop();
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onKey(String text) {
                if (!text.isEmpty()) setUnsplashKey(text.trim());
            }
        });
        drop.unsplashKey = true;
        drop.only("/key");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/key", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.paste_your_unsplash_key) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("unsplashphone");
    }

    /** Checks the key with Unsplash, then keeps it on this TV and switches Unsplash on. */
    private void setUnsplashKey(String k) {
        host.hud(R.drawable.ic_info, act.getString(R.string.checking_the_key_with_unsplash));
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            boolean ok = Gallery.checkUnsplash(k);
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen()) return;
                if (!ok) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.unsplash_didnt_accept_that_key));
                    return;
                }
                Prefs.device(app).edit().putString(Prefs.UNSPLASH_KEY, k).apply();
                Prefs.set(act, Prefs.SRC_UNSPLASH, true);
                host.hud(R.drawable.ic_check, act.getString(R.string.unsplash_key_works_its_photographs));
                host.applied("sources");
                if (page.equals("unsplashphone")) {
                    stopDrop();
                    go("sources", Prefs.SRC_UNSPLASH);
                } else {
                    focusTag(Prefs.SRC_UNSPLASH);
                }
            });
        }, "unsplash-check").start();
    }

    /** The phone's page for a fanart.tv personal key, behind a QR code, as for Unsplash's. */
    private void openFanartDrop() {
        keepDrop = false;
        stopDrop();
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onKey(String text) {
                if (!text.isEmpty()) setFanartKey(text.trim());
            }
        });
        drop.fanartKey = true;
        drop.only("/key");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/key", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.paste_your_fanart_key) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("fanartphone");
    }

    /** Checks the key with fanart.tv, then keeps it on this TV: films and anime bring its art too. */
    private void setFanartKey(String k) {
        host.hud(R.drawable.ic_info, act.getString(R.string.checking_the_key_with_fanart));
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            boolean ok = Gallery.checkFanart(k);
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen()) return;
                if (!ok) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.fanart_didnt_accept_that_key));
                    return;
                }
                Prefs.device(app).edit().putString(Prefs.FANART_KEY, k).apply();
                host.hud(R.drawable.ic_check, act.getString(R.string.fanart_key_works));
                if (page.equals("fanartphone")) {
                    stopDrop();
                    go("sources", "src:fanart");
                } else {
                    focusTag("src:fanart");
                }
            });
        }, "fanart-check").start();
    }

    /** The phone's page for the key, behind a QR code, open while this page is. */
    private void openKeyDrop() {
        keepDrop = false;
        stopDrop();
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onKey(String text) {
                if (!text.isEmpty()) setTmdbKey(text);
            }
        });
        drop.only("/key");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/key", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.paste_your_tmdb_key) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("tmdbphone");
    }

    /** Wireless debugging's code, typed on the phone while the TV's pairing dialog stays open. */
    private void openPair() {
        stopDropNow();
        keepDrop = true;
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onPairCode(String code) {
                host.hud(R.drawable.ic_info, act.getString(R.string.pairing_with_the_tv));
                new SafeThread(() -> {
                    String r = Adb.pair(act, code);
                    act.runOnUiThread(() -> {
                        if (act.isDestroyed() || !isOpen()) return;
                        adbState = r;
                        host.hud(r.equals(Adb.OK) || r.equals(Adb.OPEN_DOOR) ? R.drawable.ic_check : R.drawable.ic_info,
                                r.equals(Adb.OK) || r.equals(Adb.OPEN_DOOR) ? act.getString(R.string.paired_and_connected) : r.equals(Adb.DENIED)
                                        ? act.getString(R.string.that_code_didnt_match_send) : act.getString(R.string.no_pairing_dialog_found_open));
                        if (Adb.on(act)) {
                            stopDropNow();
                            if (isOpen() && page.equals("pair")) {
                                go("tv", "adb:setup");
                            }
                        }
                    });
                }, "pair").start();
            }
        });
        drop.only("/pair");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/pair", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.type_the_pairing_code) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("pair");
    }

    /** Save or bring back your setup, from the phone, behind a QR code. */
    private void openBackup() {
        keepDrop = false;
        stopDrop();
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onRestored(int count) {
                host.hud(R.drawable.ic_check, act.getResources().getQuantityString(R.plurals.setup_is_back, count, count));
                stopDrop();
                // every profile, order and choice read afresh
                host.applied("profile");
                if (isOpen()) go("");
            }
        });
        drop.only("/backup", "/backup.json", "/restore");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/backup", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.save_or_bring_back) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("backup");
    }

    private boolean confirmClearTrouble;
    private int troubleGen;
    /** What the Problem reports page lists: read off the main thread as it opens. */
    private java.util.List<Trouble.Item> troubles = new java.util.ArrayList<>();

    /** What went wrong lately, read on the phone behind a QR code (see {@link Trouble}). */
    private void openTrouble() {
        keepDrop = false;
        stopDrop();
        confirmClearTrouble = false;
        troubles = new java.util.ArrayList<>();
        drop = new Drop(act, new Drop.Quiet());
        drop.only("/report", "/report.txt");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/report", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.read_the_report) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("trouble");
        final int gen = ++troubleGen;
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            final java.util.List<Trouble.Item> read = Trouble.items(app);
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen() || gen != troubleGen) return;
                troubles = read != null ? read : new java.util.ArrayList<>();
                if (page.equals("trouble")) build();
            });
        }, "trouble-read").start();
    }

    private String artPkg, artLabel = "";

    /** An app's own picture, from the phone: opened from its tile's menu. */
    void art(String pkg, String label) {
        keepDrop = false;
        stopDrop();
        artPkg = pkg;
        artLabel = label;
        drop = new Drop(act, new Drop.Quiet() {
            @Override
            public void onArt(String p) {
                host.hud(R.drawable.ic_check, act.getString(R.string.new_picture_for, artLabel));
                host.applied("art");
                if (page.equals("art")) build();
            }
        });
        drop.artFor = pkg;
        drop.only("/art");
        String url = drop.start();
        keyCard = qrCard(url == null ? null : url + "/art", url != null ? act.getString(R.string.scan_with_your_phone) : act.getString(R.string.not_connected),
                url != null ? act.getString(R.string.choose_a_picture) : act.getString(R.string.no_network), url != null ? act.getString(R.string.same_wi_fi_no_app) : act.getString(R.string.connect_the_tv_to_wi));
        go("art");
    }

    /** Signing in to TMDB: a token, approved on the phone from a QR code, then a session kept on the TV. */
    private void signIn() {
        authToken = null;
        authCard = qrCard(null, act.getString(R.string.one_moment), act.getString(R.string.asking_tmdb), "");
        go("tmdbauth");
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            String t;
            try {
                t = Picks.requestToken(app);
            } catch (Exception e) {
                t = null;
            }
            final String token = t;
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen() || !page.equals("tmdbauth")) return;
                if (token == null) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.couldnt_reach_tmdb_check_the));
                    back();
                    return;
                }
                authToken = token;
                authCard = qrCard(Picks.approveUrl(token), act.getString(R.string.scan_with_your_phone), act.getString(R.string.approve_aura_on_tmdb), act.getString(R.string.waiting_for_you_to_approve));
                build();
                waitForApproval(token, 0);
            });
        }, "tmdb-token").start();
    }

    /** Asks every three seconds whether the token was approved, for five minutes at most. */
    private void waitForApproval(String token, int tries) {
        final android.content.Context app = act.getApplicationContext();
        if (approvalPoll != null) rows.removeCallbacks(approvalPoll);
        approvalPoll = () -> {
            if (act.isDestroyed() || !token.equals(authToken) || !isOpen()) return;
            new SafeThread(() -> {
                boolean ok;
                try {
                    ok = Picks.finishSignIn(app, token);
                } catch (org.json.JSONException e) {
                    ok = false;
                }
                final boolean done = ok;
                act.runOnUiThread(() -> {
                    if (act.isDestroyed() || !isOpen() || !token.equals(authToken)) return;
                    if (done) {
                        authToken = null;
                        approvalPoll = null;
                        host.hud(R.drawable.ic_check, act.getString(R.string.signed_in_as, Picks.user(act)) + " · " + act.getString(R.string.picks_from_your_watchlist));
                        go("picks", "pk:auth");
                        tasteChanged();
                    } else if (tries < 100) {
                        waitForApproval(token, tries + 1);
                    }
                });
            }, "tmdb-session").start();
        };
        rows.postDelayed(approvalPoll, 3000);
    }

    /** A QR code with what it's for beside it. */
    private View qrCard(String url, String kicker, String head, String sub) {
        LinearLayout card = new LinearLayout(act);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(2), 0, 0, 0);
        Qr qr = url != null ? Qr.tryEncode(url) : null;
        View code = qr != null ? new Code(act, qr) : new View(act);
        card.addView(code, new LinearLayout.LayoutParams(Ui.dp(184), Ui.dp(184)));
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView k = Ui.caps(act, 7.5f, 0x99FFFFFF, 0.28f);
        k.setText(kicker);
        col.addView(k);
        TextView t = Ui.text(act, 15, Ui.semibold, 0xFFFFFFFF);
        t.setSingleLine(false);
        t.setMaxLines(2);
        t.setText(head);
        col.addView(t, lp(0, 14));
        TextView s = Ui.text(act, 12, Ui.regular, 0xA6FFFFFF);
        s.setSingleLine(false);
        s.setMaxLines(3);
        s.setText(sub);
        col.addView(s, lp(0, 6));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cl.leftMargin = Ui.dp(20);
        card.addView(col, cl);
        return card;
    }


    /**
     * Everything Aura changed is handed back (Home, the screensaver, Block ads, its Home button and
     * standby admin), then Android's own uninstall asks. Without this, an app holding a device
     * admin can't be uninstalled at all: Android's settings refuse.
     */
    private void removeAura() {
        if (Safety.originalDisabled(act) && !Adb.on(act)) {
            confirmRemove = false;
            host.hud(R.drawable.ic_info, act.getString(R.string.connect_in_set_up_on));
            go("tv");
            return;
        }
        if (!confirmRemove) {
            confirmRemove = true;
            build();
            return;
        }
        confirmRemove = false;
        final android.content.Context app = act.getApplicationContext();
        Power.setSleep(app, 0);
        if (Shield.allowed(app) && Shield.on(app)) Shield.set(app, false);
        if (Ambient.canSet(app) && Ambient.chosen(app)) Ambient.choose(app, false);
        HomeKeys.setTakeover(app, false);
        // without the secure-settings permission the service can only be switched off over debugging
        final boolean keysOn = HomeKeys.on(app) && !HomeKeys.set(app, false);
        if (Compat.hasDeviceAdmin(app)) {
            try {
                android.app.admin.DevicePolicyManager dpm = Compat.svc(app, android.app.admin.DevicePolicyManager.class);
                android.content.ComponentName admin = new android.content.ComponentName(app, SleepAdmin.class);
                if (dpm != null && dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin);
            } catch (RuntimeException ignored) {
            }
        }
        host.hud(R.drawable.ic_info, act.getString(R.string.handing_the_tv_back));
        new SafeThread(() -> {
            if (Adb.on(app)) Safety.restoreHome(app, keysOn);
            // a moment for Android to let go of the admin before it's asked to uninstall
            android.os.SystemClock.sleep(800);
            act.runOnUiThread(() -> {
                if (act.isDestroyed()) return;
                try {
                    act.startActivity(new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + act.getPackageName()))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.uninstall_aura_in_androids_settings));
                }
            });
        }, "remove").start();
    }

    private static final String[] KEY_ACTIONS = {
            HomeKeys.ACTION_NIGHT_GLASS, HomeKeys.ACTION_SCREEN_OFF, HomeKeys.ACTION_CC,
            HomeKeys.ACTION_INPUTS, HomeKeys.ACTION_SWITCHER, HomeKeys.ACTION_ALL_APPS,
            HomeKeys.ACTION_TV_SETTINGS, HomeKeys.ACTION_SKIP, HomeKeys.ACTION_APP_FLIP
    };
    private static final int[] KEY_ACTION_NAMES = {
            R.string.key_action_night_glass, R.string.key_action_screen_off, R.string.key_action_cc,
            R.string.key_action_inputs, R.string.key_action_switcher, R.string.key_action_all_apps,
            R.string.android_settings, R.string.key_action_skip, R.string.key_action_app_flip
    };

    /** Remote buttons: press one, pick an Aura action or an app; the list of those given so far, each removable. */
    private void buildKeys() {
        detailTitle(R.string.remote_buttons);
        if (newKey != null) {
            final String id = HomeKeys.id(newKey[0], newKey[1]);
            note.setText(act.getString(R.string.which_app_should_open, HomeKeys.keyName(id)));
            section("AURA");
            for (int i = 0; i < KEY_ACTIONS.length; i++) {
                final String target = KEY_ACTIONS[i];
                final String label = act.getString(KEY_ACTION_NAMES[i]);
                add(label, "", "ka:" + target, () -> {
                    HomeKeys.give(act, newKey[0], newKey[1], target);
                    host.hud(R.drawable.ic_check, act.getString(R.string.key_opens_app, HomeKeys.keyName(id), label));
                    newKey = null;
                    build();
                    focusTag("key:" + id);
                });
            }
            section(act.getString(R.string.apps));
            for (AppRepo.App a : host.apps()) {
                add(a.label, "", "ka:" + a.pkg, () -> {
                    HomeKeys.give(act, newKey[0], newKey[1], a.pkg);
                    host.hud(R.drawable.ic_check, act.getString(R.string.key_opens_app, HomeKeys.keyName(id), a.label));
                    newKey = null;
                    build();
                    focusTag("key:" + id);
                });
            }
            return;
        }
        note.setText(teachingKey ? act.getString(R.string.press_the_button_on_the)
                : act.getString(R.string.give_any_button_on_the));
        for (java.util.Map.Entry<String, String> k : HomeKeys.keys(act).entrySet()) {
            final String tag = "key:" + k.getKey(), id = k.getKey();
            add(HomeKeys.keyName(id), tag.equals(confirmKey) ? act.getString(R.string.press_ok_again_to_remove) : appLabel(k.getValue()), tag, () -> {
                if (!tag.equals(confirmKey)) {
                    confirmKey = tag;
                    build();
                    return;
                }
                confirmKey = null;
                HomeKeys.forget(act, id);
                build();
                focusTag("keys:add");
            });
        }
        add(act.getString(R.string.add_a_button), teachingKey ? act.getString(R.string.press_it_now) : "", "keys:add", this::teachKey);
    }

    private String appLabel(String pkg) {
        for (int i = 0; i < KEY_ACTIONS.length; i++) {
            if (KEY_ACTIONS[i].equals(pkg)) return act.getString(KEY_ACTION_NAMES[i]);
        }
        for (AppRepo.App a : host.apps()) if (a.pkg.equals(pkg)) return a.label;
        return pkg;
    }

    /**
     * Which category rows have no apps, by id: worked out once a visit to Home screen or Categories
     * (each asks Android about every app, and those pages are drawn again on every OK), and again
     * after a change from outside (an app installed or removed, another profile).
     */
    private final java.util.Map<String, Boolean> catsEmpty = new java.util.HashMap<>();

    /** Whether a category row would have no apps on home right now (All apps always has them). */
    private boolean catEmpty(Categories.Cat k) {
        if (k.id.equals(Categories.ALL)) return false;
        Boolean known = catsEmpty.get(k.id);
        if (known != null) return known;
        java.util.Set<String> hidden = Prefs.hidden(act);
        List<String> installed = new java.util.ArrayList<>();
        for (AppRepo.App a : host.apps()) if (!hidden.contains(a.pkg)) installed.add(a.pkg);
        boolean empty = Categories.members(act, k, AppRepo.order(Prefs.of(act)), installed).isEmpty();
        catsEmpty.put(k.id, empty);
        return empty;
    }

    /** Listens for the next button (Home button in apps does the listening), for thirty seconds. */
    private void teachKey() {
        if (teachingKey) return;
        boolean ok = HomeKeys.teach((code, scan) -> act.runOnUiThread(() -> {
            if (act.isDestroyed() || !isOpen() || !teachingKey) return;
            teachingKey = false;
            if (teachTimeout != null) {
                rows.removeCallbacks(teachTimeout);
                teachTimeout = null;
            }
            newKey = new int[]{code, scan};
            if (page.equals("keys")) go("keys");
        }));
        if (!ok) {
            host.hud(R.drawable.ic_info, act.getString(R.string.switch_on_home_button_in));
            return;
        }
        teachingKey = true;
        build();
        if (teachTimeout != null) rows.removeCallbacks(teachTimeout);
        teachTimeout = () -> {
            teachTimeout = null;
            if (!teachingKey) return;
            teachingKey = false;
            HomeKeys.stopTeaching();
            if (!act.isDestroyed() && isOpen() && page.equals("keys")) build();
        };
        rows.postDelayed(teachTimeout, 30_000);
    }

    private String homeStatus(HomeRole.Route route) {
        if (HomeRole.needsRetest(act, route)) return act.getString(R.string.home_again);
        if (HomeRole.confirmed(act, route)) return act.getString(Prefs.device(act).getBoolean(HomeRole.SURVIVED, false)
                ? R.string.home_survived : R.string.home_confirmed);
        switch (route) {
            case DEFAULT: return act.getString(R.string.home_default_test);
            case REDIRECT: return act.getString(R.string.opens_aura);
            case STARTING: return act.getString(R.string.home_pending);
            case EXTERNAL: return act.getString(R.string.app_info);
            default: return act.getString(R.string.opens_name_ok_to_change, HomeRole.other(act));
        }
    }

    private void requestHome() {
        if (Profiles.kids(act)) return;
        if (HomeRole.external(act) || (HomeRole.needsSetup(act) && !HomeRole.byHand(act)
                && !Compat.granted(act, android.Manifest.permission.WRITE_SECURE_SETTINGS))) {
            go("tv");
            return;
        }
        String message = HomeRole.make(act);
        if (message != null) host.hud(R.drawable.ic_info, message);
        if (HomeRole.route(act) == HomeRole.Route.APP && !HomeRole.waiting && message != null) {
            go("tv");
            return;
        }
        build();
        focusTag("role");
    }

    private void buildHomeTest() {
        HomeRole.Route route = HomeRole.route(act);
        detailTitle(R.string.home_button);
        boolean setup = HomeRole.setupOwnsHome(act);
        if (setup) {
            section(act.getString(R.string.home_setup_active));
            add(act.getString(R.string.android_settings), "", "role:settings",
                    () -> host.open(new Intent(Settings.ACTION_SETTINGS), panel));
        }
        if (route == HomeRole.Route.APP || route == HomeRole.Route.EXTERNAL) {
            note.setText(setup ? act.getString(R.string.home_setup_help) :
                    HomeKeys.wanted(act) ? act.getString(R.string.home_keys_stopped) : homeStatus(route));
            add(act.getString(R.string.make_aura_your_home), "", "role:setup", this::requestHome);
            return;
        }
        note.setText(act.getString(HomeRole.needsRetest(act, route) ? R.string.home_retest_help :
                route.testable() ? R.string.home_test_how : R.string.home_pending_detail));
        // Opening Settings or returning with Back is inconclusive. Default focus is a harmless recheck.
        add(act.getString(R.string.home_recheck), homeStatus(route), "role:refresh", this::build);
        if (route.testable()) {
            add(act.getString(R.string.home_test_yes), "", "role:yes", () -> {
                if (HomeRole.confirm(act, route)) go("", "role");
                else build();
            });
            add(act.getString(R.string.home_test_no), "", "role:no", () -> {
                HomeRole.forgetTest(act);
                go("tv");
            });
        } else {
            add(act.getString(R.string.set_up_on_this_tv), "", "role:setup", () -> go("tv"));
        }
        if (route != HomeRole.Route.DEFAULT) {
            add(act.getString(R.string.home_restore), HomeRole.other(act), "role:restore", () -> {
                HomeKeys.setTakeover(act, false);
                go("", "role");
            });
        } else {
            Intent chooser = new Intent(Settings.ACTION_HOME_SETTINGS);
            if (HomeRole.real(act, chooser)) {
                add(act.getString(R.string.android_settings), "", "role:chooser", () -> host.open(chooser, panel));
            }
        }
    }

    /** Set up on this TV: connect to the TV's own debugging port, then grant what a PC would. */
    private void buildTv() {
        detailTitle(R.string.set_up_on_this_tv);
        if (HomeRole.external(act)) {
            note.setText(act.getString(R.string.move_aura_internal));
            add(act.getString(R.string.app_info), "", "adb:storage", () ->
                    host.open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + act.getPackageName())), panel));
            return;
        }
        note.setText(adbNote());
        if (act instanceof HomeActivity && !Profiles.kids(act) && !Adb.on(act) && (Trouble.fireTv(act) || adbState.equals(Adb.SHUT))) {
            add(act.getString(R.string.from_a_computer), act.getString(R.string.home_button),
                    "adb:pc", () -> ((HomeActivity) act).openComputerSetup());
        }
        add(act.getString(R.string.connect), adbState.equals("asking") ? act.getString(R.string.waiting_for_you) : Adb.on(act) ? act.getString(R.string.connected) : act.getString(R.string.not_connected_2), "adb:connect", this::adbConnect);
        if (setupNote.isEmpty()) setupNote = Prefs.device(act).getString("setup_note", "");
        if (Adb.on(act)) add(act.getString(R.string.free_up_memory), act.getString(R.string.free_up_memory_sub), "debloat", () -> {
            dbMem = null;
            dbFound = null;
            go("debloat");
        });
        if (Adb.on(act) || setupRunning) add(act.getString(R.string.switch_everything_on), setupNote.isEmpty() ? act.getResources().getQuantityString(R.plurals.n_extras, Adb.setup(act).length, Adb.setup(act).length) : setupNote, "adb:setup", this::adbSetup);
        // the TV's own home screen, switched off (never Google TV's or Xiaomi's), or back on: Google TV's
        // in its own words, any other by its name
        Object[] home = tvHomeInfo();
        String tvHome = Adb.on(act) ? (String) home[0] : null;
        if (tvHome != null) {
            boolean gtv = tvHome.equals(Safety.GOOGLE_TV_HOME);
            String name = (String) home[1];
            if ((Boolean) home[2]) {
                add(act.getString(R.string.retire_tv_home_row, name), act.getString(confirmRetire ? R.string.press_ok_again : R.string.retire_tv_home_sub),
                        "adb:gtv", () -> retireGoogleHome(true));
            } else {
                add(gtv ? act.getString(R.string.bring_back_google_tv_home) : act.getString(R.string.bring_back_tv_home_row, name),
                        act.getString(gtv ? R.string.restores_voice_search_side_panel : R.string.bring_back_tv_home_sub), "adb:gtv", () -> retireGoogleHome(false));
            }
        }
        // newer TVs without plain network debugging: wireless debugging, paired with a code typed on the phone
        if (!Adb.on(act) && Adb.wireless(act)) add(act.getString(R.string.use_wireless_debugging), act.getString(R.string.pair_with_a_code), "adb:pair", this::openPair);
        // the open door shuts with a setting Aura may change once setup has granted it
        if (Adb.on(act) && Adb.unguarded(act) && Compat.granted(act, android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
            add(act.getString(R.string.turn_network_debugging_off), confirmAdbOff ? act.getString(R.string.press_ok_again) : act.getString(R.string.closes_the_open_door), "adb:off", this::adbOff);
        }
        // the page Developer options are on, or About while they're off (pressing Build seven times there
        // switches them on); the TV's Settings when this TV has no such page. Checked first, as opening
        // one closes Settings and swallows any failure. Fire TV hides them behind its own name in About
        boolean dev = Adb.devOptionsOn(act), fire = Trouble.fireTv(act);
        String want = dev ? Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS : Settings.ACTION_DEVICE_INFO_SETTINGS;
        final String devPage = HomeRole.real(act, new Intent(want)) ? want : Settings.ACTION_SETTINGS;
        String devSays = !Adb.devOptionsSeen(act) ? act.getString(fire ? R.string.off_fire_press_name_7 : R.string.off_about_press_build_7)
                : act.getString(devPage.equals(Settings.ACTION_SETTINGS) ? R.string.android_settings : fire ? R.string.adb_debugging_is_here : R.string.usb_debugging_is_here);
        add(act.getString(R.string.developer_options), devSays, "adb:dev", () -> host.open(new Intent(devPage), panel));
        Intent xray = new Intent().setClassName("com.amazon.ssm", "com.amazon.ssm.ControlPanel");
        if (Compat.resolves(act, xray)) {
            add(act.getString(R.string.system_xray), act.getString(R.string.cpu_memory_and_network_overlay), "adb:xray",
                    () -> host.open(xray.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), panel));
        }
    }

    /**
     * Free up memory: the apps the TV came with and what each uses now (both read once a visit, off
     * the main thread: asking Android for every installed app took a good part of a second on a
     * slow TV, and this page is drawn again on every OK), the app asking for a second OK, a change under way.
     */
    private java.util.Map<String, Integer> dbMem;
    private List<Debloat.Found> dbFound;
    private String dbConfirm;
    private boolean dbBusy, dbReading, trimmingCache;

    private String freeStorage() {
        try {
            android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            return android.text.format.Formatter.formatShortFileSize(act, sf.getAvailableBytes());
        } catch (RuntimeException e) {
            return "";
        }
    }

    private void trimCache() {
        if (trimmingCache) return;
        if (!Adb.on(act)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.trim_cache_needs_setup));
            return;
        }
        trimmingCache = true;
        build();
        focusTag("db:cache");
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            List<String> res = Adb.run(app, "pm trim-caches 999G");
            final boolean ok = res != null;
            act.runOnUiThread(() -> {
                trimmingCache = false;
                if (act.isDestroyed()) return;
                if (!ok) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.couldnt_reach_the_tvs_debugging));
                } else {
                    // the free space can't always be read: then the message goes without it
                    String free = freeStorage();
                    host.hud(R.drawable.ic_check, free.isEmpty() ? act.getString(R.string.trim_cache_done_plain) : act.getString(R.string.trim_cache_done, free));
                }
                if (isOpen() && page.equals("debloat")) {
                    build();
                    focusTag("db:cache");
                }
            });
        }, "trim-cache", () -> {
            trimmingCache = false;
            if (!act.isDestroyed() && isOpen() && page.equals("debloat")) build();
        }).start();
    }

    private void buildDebloat() {
        detailTitle(R.string.free_up_memory);
        note.setText(act.getString(R.string.debloat_note));
        String free = freeStorage();
        if (!free.isEmpty()) rowHelp.put("db:cache", act.getString(R.string.trim_cache_sub, free));
        add(act.getString(R.string.trim_cache), trimmingCache ? act.getString(R.string.clearing_caches) : free, "db:cache", this::trimCache);
        if ((dbMem == null || dbFound == null) && !dbReading) {
            dbReading = true;
            final android.content.Context app = act.getApplicationContext();
            new SafeThread(() -> {
                List<Debloat.Found> f;
                try {
                    f = Debloat.present(app);
                } catch (RuntimeException e) {
                    // the list of apps too large for Android to hand over (older TVs): nothing to offer this time
                    Trouble.caught("free up memory", e);
                    f = new java.util.ArrayList<>();
                }
                final List<Debloat.Found> found = f;
                final java.util.Map<String, Integer> m = Debloat.memory();
                act.runOnUiThread(() -> {
                    dbReading = false;
                    if (act.isDestroyed() || !isOpen()) return;
                    dbFound = found;
                    dbMem = m;
                    if (page.equals("debloat")) {
                        // the list arrives: redrawn, focus kept on its row or moved to first row
                        View fv = act.getCurrentFocus();
                        Object t = fv != null ? fv.getTag() : null;
                        build();
                        if (!(t instanceof String && focusTag((String) t))) focusFirst();
                    }
                });
            }, "debloat-read", () -> {
                dbReading = false;
                if (!act.isDestroyed() && isOpen() && page.equals("debloat")) build();
            }).start();
        }
        if (dbFound == null) {
            TextView loading = Ui.text(act, 12.5f, Ui.medium, 0x8CFFFFFF);
            loading.setText(act.getString(R.string.reading_apps));
            loading.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(16), Ui.dp(12));
            rows.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        List<Debloat.Found> found = dbFound;
        if (found.isEmpty()) {
            note.setText(act.getString(R.string.debloat_nothing));
            return;
        }
        final List<String> offer = new java.util.ArrayList<>(), off = new java.util.ArrayList<>();
        for (Debloat.Found f : found) {
            if (f.on && f.item.recommended) offer.add(f.pkg);
            if (!f.on) off.add(f.pkg);
        }
        if (!offer.isEmpty()) {
            add(act.getString(R.string.switch_off_recommended), act.getResources().getQuantityString(R.plurals.n_apps, offer.size(), offer.size()),
                    "db:all", () -> runDebloat(offer, true, "db:all"));
        }
        section(act.getString(R.string.apps_it_came_with));
        for (final Debloat.Found f : found) {
            String tag = "db:" + f.pkg;
            Integer mb = dbMem != null ? dbMem.get(f.pkg) : null;
            String value = f.pkg.equals(dbConfirm) ? act.getString(R.string.press_ok_again)
                    : f.on ? act.getString(R.string.on) + (mb != null && mb > 0 ? " · " + act.getString(R.string.n_mb, mb) : "") : act.getString(R.string.off);
            rowHelp.put(tag, act.getString(f.item.what) + (f.item.lose != 0 ? "\n\n" + act.getString(f.item.lose) : ""));
            add(f.label, value, tag, () -> {
                // what you'd notice going is said first, and asked twice
                if (f.on && f.item.lose != 0 && !f.pkg.equals(dbConfirm)) {
                    dbConfirm = f.pkg;
                    build();
                    focusTag(tag);
                    return;
                }
                dbConfirm = null;
                runDebloat(java.util.Collections.singletonList(f.pkg), f.on, tag);
            });
        }
        if (!off.isEmpty()) add(act.getString(R.string.turn_all_back_on), "", "db:on", () -> runDebloat(off, false, "db:on"));
    }

    /** Switches these apps off (or on) one by one over debugging, then says how it went. */
    private void runDebloat(List<String> pkgs, boolean switchOff, String focus) {
        if (dbBusy) return;
        dbBusy = true;
        host.hud(R.drawable.ic_info, act.getString(switchOff ? R.string.switching_off : R.string.switching_on));
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            int done = 0;
            boolean reached = true;
            for (String pkg : pkgs) {
                Boolean ok = Debloat.set(app, pkg, switchOff);
                if (ok == null) {
                    reached = false;
                    break;
                }
                if (ok) done++;
            }
            final int n = done;
            final boolean r = reached;
            act.runOnUiThread(() -> {
                dbBusy = false;
                dbMem = null;
                dbFound = null;
                if (act.isDestroyed()) return;
                host.hud(r && n > 0 ? R.drawable.ic_check : R.drawable.ic_info, !r ? act.getString(R.string.couldnt_reach_the_tvs_debugging)
                        : n == 0 ? act.getString(R.string.android_didnt_allow_that_change)
                        : act.getResources().getQuantityString(switchOff ? R.plurals.n_apps_off : R.plurals.n_apps_on, n, n));
                // an app switched off (or on) leaves home's rows (or comes back)
                if (n > 0) host.applied("apps");
                if (isOpen() && page.equals("debloat")) {
                    build();
                    focusTag(focus);
                }
            });
        }, "debloat", () -> {
            dbBusy = false;
            if (!act.isDestroyed() && isOpen() && page.equals("debloat")) build();
        }).start();
    }

    /** The category row open in Settings, and Delete pressed once. */
    private String catId;
    private boolean confirmCatDelete;

    /** One category row: shown or not, its order, its place on home; your own can be deleted. */
    private void buildCategory() {
        Categories.Cat k = Categories.find(Categories.all(act), catId);
        if (k == null) {
            detailTitle(R.string.categories);
            note.setText("");
            return;
        }
        final String id = k.id;
        detailTitle(Categories.name(act, k));
        note.setText(act.getString(k.id.equals(Categories.ALL) ? R.string.category_all_note
                : k.auto != null ? R.string.category_auto_note : R.string.category_own_note));
        Runnable changed = () -> {
            host.applied("apps");
            build();
        };
        // All apps stays: hidden, every app outside the other rows (and every folder) would be out of reach
        if (!k.id.equals(Categories.ALL)) add(act.getString(R.string.show_in_all_apps), k.hidden ? act.getString(R.string.off) : act.getString(R.string.on), "c:show", null, () -> {
            Categories.setHidden(act, id, !k.hidden);
            changed.run();
            focusTag("c:show");
        }, !k.hidden);
        if (!k.id.equals(Categories.ALL)) {
            add(act.getString(R.string.sort_by), act.getString(Categories.sortName(k.sort)), "c:sort", () -> {
                Categories.nextSort(act, id);
                changed.run();
                focusTag("c:sort");
            });
        }
        add(act.getString(R.string.move_up), "", "c:up", () -> {
            Categories.move(act, id, -1);
            changed.run();
            focusTag("c:up");
        });
        add(act.getString(R.string.move_down), "", "c:down", () -> {
            Categories.move(act, id, 1);
            changed.run();
            focusTag("c:down");
        });
        if (!Categories.builtIn(k)) {
            add(act.getString(R.string.delete_category), confirmCatDelete ? act.getString(R.string.press_ok_again) : "", "c:del", () -> {
                if (!confirmCatDelete) {
                    confirmCatDelete = true;
                    build();
                    focusTag("c:del");
                    return;
                }
                confirmCatDelete = false;
                Categories.delete(act, id);
                host.applied("apps");
                go("cats");
            });
        }
    }

    private void toggle(String label, String key, String onText, String offText, String what) {
        boolean on = Prefs.on(act, key);
        add(label, on ? onText : offText, key, null, () -> {
            boolean next = !Prefs.on(act, key);
            Prefs.set(act, key, next);
            host.applied(what);
            // Standalone switches don't change the wording or visibility of any other option.
            if (Prefs.PARALLAX.equals(key) || Prefs.INPUT_PREVIEW.equals(key)) {
                View option = rows.findViewWithTag(key);
                if (option == null) return;
                Switch toggle = (Switch) option.findViewWithTag("switch");
                toggle.on = next;
                toggle.invalidate();
            } else build();
            // rebuilding the app grid (tiles, names) takes focus away: stay on the row you pressed
            focusTag(key);
        }, on);
    }

    private boolean focusTag(String tag) {
        if (tag == null) return false;
        for (int i = 0; i < rows.getChildCount(); i++) {
            if (tag.equals(rows.getChildAt(i).getTag())) return rows.getChildAt(i).requestFocus();
        }
        return false;
    }

    private void focusReturn(String fallback) {
        String ret = inputReturnTag != null ? inputReturnTag : fallback;
        inputReturnTag = null;
        if (ret != null && focusTag(ret)) return;
        focusFirst();
    }

    // ---- from your phone ---------------------------------------------------------------------

    // ---- animation speed ------------------------------------------------------------------------

    private static final String[] ANIM_KEYS = {Settings.Global.WINDOW_ANIMATION_SCALE,
            Settings.Global.TRANSITION_ANIMATION_SCALE, Settings.Global.ANIMATOR_DURATION_SCALE};

    private float animScale() {
        return Settings.Global.getFloat(act.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }

    private String animLabel() {
        float s = animScale();
        return s <= 0f ? act.getString(R.string.off) : s < 0.75f ? act.getString(R.string.fast) : s > 1.25f ? act.getString(R.string.slow) : act.getString(R.string.normal);
    }

    /**
     * The whole TV's animation speed, the developer-options trick: Normal, Fast (half as long:
     * every app and menu feels quicker), or Off. Aura's own motion follows the same setting.
     */
    private void cycleAnim(int dir, boolean clicked) {
        if (!Shield.allowed(act)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.connect_in_set_up_on_2));
            if (clicked) go("tv");
            return;
        }
        final float[] steps = {1f, 0.5f, 0f};
        float s = animScale();
        int cur = s <= 0f ? 2 : s < 0.75f ? 1 : 0;
        float next = steps[Compat.mod(cur + dir, steps.length)];
        try {
            for (String k : ANIM_KEYS) Settings.Global.putFloat(act.getContentResolver(), k, next);
        } catch (RuntimeException e) {
            host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
            return;
        }
        host.hud(R.drawable.ic_bolt, next == 0.5f ? act.getString(R.string.everything_moves_twice_as_fast) : next == 0f ? act.getString(R.string.animations_off) : act.getString(R.string.animations_back_to_normal));
        build();
        focusTag("anim");
    }

    // ---- set up on this TV ----------------------------------------------------------------------

    private boolean confirmRetire;

    /** Switches the TV's own home screen off, or back on, over ADB. */
    private void retireGoogleHome(boolean retire) {
        if (retire && !confirmRetire) {
            confirmRetire = true;
            build();
            focusTag("adb:gtv");
            return;
        }
        confirmRetire = false;
        final android.content.Context app = act.getApplicationContext();
        new SafeThread(() -> {
            final boolean gtv = Safety.GOOGLE_TV_HOME.equals(Safety.tvHome(app));
            final String name = Safety.tvHomeName(app);
            Boolean took = Safety.retireTvHome(app, retire);
            act.runOnUiThread(() -> {
                tvHomeCache = null;
                if (act.isDestroyed()) return;
                if (took == null) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.couldnt_reach_the_tvs_debugging));
                } else if (!took) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.android_didnt_allow_that_change));
                } else if (retire) {
                    host.hud(R.drawable.ic_check, act.getString(R.string.tv_home_retired, name));
                } else {
                    host.hud(R.drawable.ic_check, gtv ? act.getString(R.string.google_tv_home_is_back) : act.getString(R.string.tv_home_back, name));
                }
                if (isOpen() && page.equals("tv")) {
                    build();
                    focusTag("adb:gtv");
                }
            });
        }, "gtv-home").start();
    }

    /**
     * The TV's own home screen ({@code {package, name, switched on}}), asked of Android once a
     * visit to the page: it is drawn a dozen times while debugging is set up, and each of the
     * three questions was several calls into Android.
     */
    private Object[] tvHomeCache;

    private Object[] tvHomeInfo() {
        if (tvHomeCache == null) {
            String pkg = Safety.tvHome(act);
            tvHomeCache = new Object[]{pkg, pkg != null ? Safety.tvHomeName(act) : "", pkg != null && Safety.tvHomeOn(act)};
        }
        return tvHomeCache;
    }

    private String adbNote() {
        if (confirmRetire) return act.getString(R.string.retire_tv_home_confirm, (String) tvHomeInfo()[1]);
        String s = adbState.isEmpty() && Adb.on(act) ? Adb.unguarded(act) ? Adb.OPEN_DOOR : Adb.OK : adbState;
        switch (s) {
            case "asking":
                return act.getString(R.string.if_android_asks_on_the);
            case Adb.OK:
                return act.getString(R.string.aura_is_connected_to_this);
            case Adb.OPEN_DOOR:
                return act.getString(R.string.careful_this_tv_let_aura);
            case Adb.SHUT:
                return act.getString(selfLinkNone || !(act instanceof HomeActivity) ? R.string.debugging_shut_to_apps : R.string.self_link_first);
            case Adb.OFF:
                return act.getString(Trouble.fireTv(act) ? R.string.fire_debugging_no_answer : R.string.debugging_is_off_in_developer);
            case Adb.DENIED:
                return act.getString(Trouble.fireTv(act) ? R.string.fire_debugging_closed : R.string.android_didnt_let_aura_in);
            case Adb.FAILED:
                return act.getString(Trouble.fireTv(act) ? R.string.fire_debugging_no_answer : R.string.couldnt_reach_the_tvs_debugging_2);
            default:
                // Home already comes to Aura: nothing left for a phone or computer to do
                if (Trouble.fireTv(act)) return act.getString(HomeRole.route(act) == HomeRole.Route.DEFAULT
                        || HomeRole.route(act) == HomeRole.Route.REDIRECT ? R.string.help_homekeys : R.string.fire_setup_hint);
                return (HomeRole.keepsHome(act) && !HomeRole.held(act) ? act.getString(R.string.keeps_the_home_button, HomeRole.otherAtStart(act)) + " " : "")
                        + act.getString(R.string.aura_switches_on_its_extras);
        }
    }

    /** A TV that can't ask for {@link SelfLink}: a phone or computer does it. */
    private boolean selfLinkNone;

    /** The TV's connection request answered. */
    void selfLinkAnswered(boolean yes) {
        if (!isOpen() || !page.equals("tv")) return;
        if (yes) {
            adbState = "";
            adbConnect();
        } else {
            build();
        }
    }

    private void adbConnect() {
        if (adbState.equals("asking") || setupRunning) return;
        if (adbState.equals(Adb.SHUT) && !selfLinkNone && act instanceof HomeActivity) {
            try {
                Intent q = SelfLink.question(act);
                if (q != null) {
                    act.startActivityForResult(q, SelfLink.REQUEST);
                    return;
                }
            } catch (RuntimeException e) {
                // a TV without that screen
                selfLinkNone = true;
                selfLinkAnswered(false);
                return;
            }
        }
        adbState = "asking";
        build();
        new SafeThread(() -> {
            String r = Adb.connect(act);
            act.runOnUiThread(() -> {
                adbState = r;
                if (act.isDestroyed()) return;
                if (r.equals(Adb.ONCE)) {
                    // in for setup only: straight on with it
                    adbState = "";
                    adbSetup();
                    return;
                }
                if (r.equals(Adb.OK)) host.hud(R.drawable.ic_check, act.getString(R.string.connected_to_this_tv));
                else if (r.equals(Adb.OPEN_DOOR)) host.hud(R.drawable.ic_info, act.getString(R.string.connected_but_the_tv_never));
                if (isOpen() && page.equals("tv")) {
                    build();
                    focusTag(Adb.on(act) ? "adb:setup" : "adb:connect");
                }
            });
        }, "adb-connect", () -> {
            adbState = "";
            if (!act.isDestroyed() && isOpen() && page.equals("tv")) build();
        }).start();
    }

    /** Runs the setup steps one by one, the row counting along; a step that fails is named. */
    private void adbSetup() {
        if (setupRunning) return;
        setupRunning = true;
        setupNote = act.getString(R.string.n_of_m, 0, Adb.setup(act).length);
        build();
        Adb.runSetup(act, new Adb.Progress() {
            @Override
            public void step(int i, int n, String name) {
                final String now = act.getString(R.string.n_of_m, i + 1, n) + " · " + (name.equals(act.getString(R.string.adb_speed)) ? act.getString(R.string.compiling_about_a_minute) : name);
                act.runOnUiThread(() -> {
                    setupNote = now;
                    if (!act.isDestroyed() && isOpen() && page.equals("tv")) build();
                });
            }

            @Override
            public void restarting(int ok, int n, List<String> failed) {
                boolean takeHome = !HomeRole.held(act);
                android.content.SharedPreferences.Editor ed = Prefs.device(act).edit().putString("setup_note", failed.isEmpty() ? act.getString(R.string.done_all_n, n)
                        : act.getString(R.string.n_of_m, ok, n) + " · " + act.getString(R.string.not_list, TextUtils.join(", ", failed)));
                if (takeHome) {
                    HomeKeys.setTakeover(act, true);
                    ed.putBoolean("home_takeover", true).putBoolean("keys_wanted", true);
                }
                ed.commit();
                if (takeHome) {
                    if (!HomeKeys.on(act)) HomeKeys.set(act, true);
                    else HomeKeys.heal(act);
                }
            }

            @Override
            public void done(int ok, int n, List<String> failed) {
                act.runOnUiThread(() -> {
                    setupRunning = false;
                    if (act.isDestroyed()) return;
                    if (!HomeRole.held(act)) {
                        HomeKeys.setTakeover(act, true);
                        if (!HomeKeys.on(act)) {
                            HomeKeys.set(act, true);
                        } else {
                            Prefs.device(act).edit().putBoolean("keys_wanted", true).apply();
                            HomeKeys.heal(act);
                        }
                    }
                    setupNote = ok == n ? act.getString(R.string.done_all_n, ok) : act.getString(R.string.n_of_m, ok, n) + " · " + act.getString(R.string.not_list, TextUtils.join(", ", failed));
                    Prefs.device(act).edit().putString("setup_note", setupNote).apply();
                    host.hud(R.drawable.ic_check, ok == n ? act.getString(R.string.everything_is_switched_on) : act.getString(R.string.n_of_m_switched_on, ok, n));
                    if (isOpen() && page.equals("tv")) {
                        build();
                        focusTag("adb:setup");
                    }
                });
            }
        });
    }

    /** Debugging off for the whole TV: nothing on the Wi-Fi gets in, Aura's own link included. */
    private void adbOff() {
        if (!confirmAdbOff) {
            confirmAdbOff = true;
            build();
            return;
        }
        confirmAdbOff = false;
        try {
            Settings.Global.putInt(act.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
        } catch (SecurityException e) {
            host.hud(R.drawable.ic_info, act.getString(R.string.the_tv_didnt_allow_that));
            return;
        }
        Prefs.device(act).edit().putBoolean("adb_ok", false).putBoolean("adb_open", false).apply();
        adbState = "";
        host.hud(R.drawable.ic_check, act.getString(R.string.network_debugging_off_the_door));
        build();
        focusTag("adb:connect");
    }

    // ---- block ads ----------------------------------------------------------------------------

    /** "In use", else the speed measured here (and whether it blocks), else what it's for. */
    private String filterValue(String host, String about, String current) {
        Long ms = probed.get(host);
        String speed = ms == null ? null : ms < 0 ? act.getString(R.string.unreachable) : ms + " ms" + (blocksAds.contains(host) ? "" : " · " + act.getString(R.string.no_blocking));
        if (host.equals(current)) return act.getString(R.string.in_use) + (speed != null ? "  ·  " + speed : "");
        return speed != null ? speed : about;
    }

    private void pickFilter(String hostname, String name) {
        if (shieldNote != null) return;
        boolean was = Shield.on(act);
        Shield.choose(act, hostname);
        if (!was) {
            host.hud(R.drawable.ic_check, act.getString(R.string.name_chosen, name) + "  ·  " + act.getString(R.string.switch_block_ads_on_to_use));
            build();
            return;
        }
        // already blocking: the TV moves to the new filter now, and it's checked like a fresh switch-on
        checkShield(name);
    }

    private void askDns() {
        inputReturnTag = focusedTag() != null ? focusedTag() : "dns:custom";
        inputFor = "dns";
        city.setImeOptions(EditorInfo.IME_ACTION_DONE);
        city.setHint(act.getString(R.string.a_dns_over_tls_hostname));
        city.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        city.setText("");
        city.setVisibility(View.VISIBLE);
        city.requestFocus();
        keyboardFor(city);
    }

    /** A hostname you typed: tried from the TV first, so a typo can never cut the internet. */
    private void setCustomDns(String hostname) {
        hideKeyboard();
        city.setVisibility(View.GONE);
        if (hostname.isEmpty()) {
            build();
            focusReturn("dns:custom");
            return;
        }
        String h = hostname.replaceFirst("^(tls|https)://", "").replaceAll("/.*$", "").toLowerCase(java.util.Locale.ROOT);
        host.hud(R.drawable.ic_info, act.getString(R.string.trying_name, h));
        new SafeThread(() -> {
            Shield.Probe p = Shield.probe(h);
            act.runOnUiThread(() -> {
                if (act.isDestroyed() || !isOpen()) return;
                if (p == null) {
                    host.hud(R.drawable.ic_info, act.getString(R.string.couldnt_reach_for_private_dns, h));
                    build();
                    focusReturn("dns:custom");
                    return;
                }
                probed.put(h, p.ms);
                if (p.blocks) blocksAds.add(h);
                pickFilter(h, h);
                build();
                focusReturn("dns:custom");
            });
        }, "dns-custom").start();
    }

    /** Measures every filter from this TV and moves focus to the fastest one that blocks ads. */
    private void findFastest() {
        if (probing) return;
        probing = true;
        build();
        new SafeThread(() -> {
            String best = null;
            long bestMs = Long.MAX_VALUE;
            for (String[] f : Shield.FILTERS) {
                Shield.Probe p = Shield.probe(f[0]);
                final long ms = p == null ? -1 : p.ms;
                final boolean blocks = p != null && p.blocks;
                act.runOnUiThread(() -> {
                    probed.put(f[0], ms);
                    if (blocks) blocksAds.add(f[0]);
                    if (!act.isDestroyed() && isOpen() && page.equals("shield")) build();
                });
                if (p != null && p.blocks && p.ms < bestMs) {
                    bestMs = p.ms;
                    best = f[1];
                }
            }
            final String b = best;
            final long bm = bestMs;
            act.runOnUiThread(() -> {
                probing = false;
                if (act.isDestroyed() || !isOpen()) return;
                host.hud(R.drawable.ic_check, b != null ? act.getString(R.string.fastest_from_this_tv, b) + "  ·  " + bm + " ms" : act.getString(R.string.none_of_the_filters_answered));
                if (page.equals("shield")) {
                    build();
                    for (String[] f : Shield.FILTERS) if (f[1].equals(b)) focusTag("dns:" + f[0]);
                }
            });
        }, "dns-probe", () -> {
            probing = false;
            if (!act.isDestroyed() && isOpen() && page.equals("shield")) build();
        }).start();
    }

    private void toggleShield() {
        if (shieldNote != null) return;
        if (!Shield.allowed(act)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.connect_in_set_up_on_3));
            go("tv");
            return;
        }
        if (Shield.on(act)) {
            Shield.set(act, false);
            host.hud(R.drawable.ic_check, act.getString(R.string.ads_are_no_longer_blocked));
            build();
            return;
        }
        if (!Shield.set(act, true)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.this_tv_didnt_allow_it));
            build();
            return;
        }
        checkShield(Shield.name(act));
    }

    /** Confirms the TV is online through the filter; if not, tries another reachable filter or switches back. */
    private void checkShield(String name) {
        shieldNote = act.getString(R.string.checking);
        build();
        new SafeThread(() -> {
            String used = name;
            String tried = Shield.host(act);
            boolean ok = Shield.verify(act), port853 = ok;
            if (!ok) {
                for (String[] f : Shield.FILTERS) {
                    if (f[0].equals(tried)) continue;
                    Shield.Probe p = Shield.probe(f[0]);
                    if (p != null && p.blocks) {
                        port853 = true;
                        Shield.choose(act, f[0]);
                        Shield.set(act, true);
                        used = f[1];
                        if (Shield.verify(act)) ok = true;
                        break;
                    }
                }
            }
            // never leave the TV without internet: switch straight back if no filter works
            if (!ok) {
                Shield.choose(act, tried);
                Shield.set(act, false);
            }
            final boolean done = ok, dot = port853;
            final String who = used;
            act.runOnUiThread(() -> {
                shieldNote = null;
                if (act.isDestroyed()) return;
                host.hud(done ? R.drawable.ic_check : R.drawable.ic_info, done ? act.getString(R.string.blocking_ads_with, who)
                        : dot ? act.getString(R.string.this_tv_ignores_private_dns)
                        : act.getString(R.string.couldnt_reach_port_853, name));
                if (isOpen()) build();
            });
        }, "shield", () -> {
            // unchecked is as bad as broken: the TV could be left without internet
            if (Shield.on(act)) Shield.set(act, false);
            shieldNote = null;
            if (!act.isDestroyed() && isOpen()) build();
        }).start();
    }

    // ---- updates ------------------------------------------------------------------------------

    private void checkUpdate() {
        updateState = "checking";
        build();
        new SafeThread(() -> {
            Updater.Release r = null;
            String state;
            try {
                r = Updater.latest();
                state = r != null && Updater.newer(r.version, Updater.installed(act)) ? "available" : "latest";
            } catch (Exception e) {
                state = "error";
            }
            final Updater.Release found = r;
            final String s = state;
            // what the page just found counts too: home's dot and message stay in step
            if (found != null) Prefs.device(act).edit().putString("update_ver", found.version).apply();
            act.runOnUiThread(() -> {
                release = found;
                updateState = s;
                updateNote = act.getString(R.string.couldnt_reach_github_check_the);
                if (!act.isDestroyed() && isOpen() && page.equals("updates")) build();
            });
        }, "update-check").start();
    }

    private void installUpdate() {
        if (release == null || updateState.equals("downloading")) return;
        if (!Updater.allowed(act)) {
            // Android asks once whether Aura may install apps. Fire TV keeps the switch in its
            // Developer options, under a name of its own, and has no "Special app access" page
            boolean fire = Trouble.fireTv(act);
            // the update stays offered: back from allowing it, Install is right there
            installHint = fire
                    ? act.getString(R.string.fire_tv_asks_once_whether)
                    : act.getString(R.string.android_asks_once_whether_aura);
            build();
            boolean opened = false;
            for (Intent i : new Intent[]{
                    new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", android.net.Uri.parse("package:" + act.getPackageName())),
                    new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES"),
                    new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                    fire ? new Intent("amazon.intent.action.MAINSETTINGS")
                            .setClassName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.MainSettingsActivity") : null}) {
                if (opened || i == null || !Compat.resolvesAllowed(act, i)) continue;
                android.content.pm.ResolveInfo ri = act.getPackageManager().resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
                String cls = ri != null && ri.activityInfo != null ? ri.activityInfo.name : null;
                if (cls == null || cls.contains("Dummy") || cls.contains("CTS")) continue;
                try {
                    HomeKeys.letTvHomePass();
                    act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    opened = true;
                } catch (RuntimeException ignored) {
                }
            }
            if (!opened) host.hud(R.drawable.ic_info, fire ? act.getString(R.string.my_fire_tv_developer_options) : act.getString(R.string.settings_apps_special_app_access));
            return;
        }
        final Updater.Release r = release;
        updateState = "downloading";
        updateNote = act.getString(R.string.starting);
        build();
        new SafeThread(() -> {
            try {
                Updater.install(act, r, (done, total) -> {
                    String t = total > 0 ? act.getString(R.string.downloading_percent, Math.round(100f * done / total)) : act.getString(R.string.downloading);
                    act.runOnUiThread(() -> {
                        if (act.isDestroyed() || t.equals(updateNote)) return;
                        updateNote = t;
                        if (isOpen() && page.equals("updates")) build();
                    });
                });
                act.runOnUiThread(() -> {
                    updateState = "available";
                    updateNote = "";
                    if (act.isDestroyed()) return;
                    if (isOpen() && page.equals("updates")) build();
                    // the TV's installer should answer within seconds; one that never does (seen on
                    // Fire TV) or that refuses gets a way round it rather than a button that does nothing
                    rows.removeCallbacks(installerSilent);
                    rows.postDelayed(installerSilent, 25_000);
                });
            } catch (Exception e) {
                Trouble.caught("update", e);
                act.runOnUiThread(() -> {
                    updateState = "error";
                    updateNote = act.getString(R.string.the_download_stopped_part_way);
                    if (!act.isDestroyed() && isOpen() && page.equals("updates")) build();
                });
            }
        }, "update", () -> {
            // an Error (out of memory on a big download) rather than an Exception: same answer
            updateState = "error";
            updateNote = act.getString(R.string.the_download_stopped_part_way);
            if (!act.isDestroyed() && isOpen() && page.equals("updates")) build();
        }).start();
    }

    /** How to let Aura install updates on this TV, shown above the notes once Android said no. */
    private String installHint;

    /** After an update was handed to the installer: no answer, or a refusal, and the Downloader way is offered. */
    private final Runnable installerSilent = () -> {
        String why = Updater.refused;
        if (Updater.answeredAt != 0 && why == null) return;
        updateState = "error";
        // a field's lambda: the panel's own act, set by the time this runs
        Activity a = SettingsPanel.this.act;
        if (a.isDestroyed()) return;
        updateNote = (why != null ? a.getString(R.string.tv_wouldnt_install_it, why) : a.getString(R.string.the_tvs_installer_didnt_answer))
                + "\n\n" + a.getString(R.string.install_it_with_downloader);
        Trouble.note("UPDATE", why != null ? "refused: " + why : "the installer never answered");
        if (isOpen() && page.equals("updates")) build();
    };

    private boolean keepDrop;
    private final Runnable stopDropIdle = this::dropIdle;

    /** The phone page has been idle a while: closed, unless it's still the page on screen. */
    private void dropIdle() {
        // still on the phone page (typing from the phone sets this timer even there): the page
        // keeps its card and its code, and waits another while
        if (isOpen() && (page.equals("drop") || page.equals("photos") || page.equals("pair")) && drop != null) {
            rows.postDelayed(stopDropIdle, 10 * 60_000L);
            return;
        }
        stopDropNow();
    }

    private void touchDropIdle() {
        if (keepDrop) {
            rows.removeCallbacks(stopDropIdle);
            rows.postDelayed(stopDropIdle, 10 * 60_000L);
        }
    }

    private String actionKindLabel(String kind) {
        if (QuickActions.KIND_WOL.equals(kind)) return act.getString(R.string.qa_tag_wake);
        if (QuickActions.KIND_WEBHOOK.equals(kind)) return act.getString(R.string.qa_tag_shortcut);
        if (QuickActions.KIND_INPUT.equals(kind)) return act.getString(R.string.qa_tag_input);
        if (QuickActions.KIND_GAME.equals(kind)) return act.getString(R.string.game_mode);
        return kind;
    }

    private String actionSummary(QuickActions.Action a) {
        if (QuickActions.KIND_WOL.equals(a.kind)) {
            String tag = act.getString(R.string.qa_tag_wake);
            return a.target.isEmpty() ? tag : tag + " · " + a.target;
        }
        if (QuickActions.KIND_WEBHOOK.equals(a.kind)) {
            String tag = act.getString(R.string.qa_tag_shortcut);
            String hostPart = a.target.replaceFirst("^https?://", "");
            return hostPart.isEmpty() ? tag : tag + " · " + hostPart;
        }
        if (QuickActions.KIND_INPUT.equals(a.kind)) {
            String tag = act.getString(R.string.qa_tag_input);
            return a.target.isEmpty() ? tag : tag + " · " + a.target;
        }
        if (QuickActions.KIND_GAME.equals(a.kind)) {
            return act.getString(QuickActions.gameModeOn(act) ? R.string.on : R.string.off);
        }
        return a.target.isEmpty() ? a.kind : a.kind + " · " + a.target;
    }

    private void openDrop() {
        openDrop(null);
    }

    private String wallpaperSummary() {
        if (Prefs.on(act, Prefs.BLACK)) return act.getString(R.string.pure_black);
        if (Prefs.tvos(act)) {
            int idx = Math.max(0, java.util.Arrays.asList(Prefs.TVOS_WALL_MODES).indexOf(Prefs.tvosWallMode(act)));
            return act.getString(Prefs.TVOS_WALL_NAMES[idx]);
        }
        return act.getString(R.string.photographs);
    }

    /** The screensaver's scene, Off last; switched off, the page's only row. */
    private void saverScene(String mode) {
        section(act.getString(R.string.saver_scene_sec));
        final List<String> modes = java.util.Arrays.asList(Prefs.SAVERS);
        String saverText = act.getString(Prefs.SAVER_NAMES[Math.max(0, modes.indexOf(mode))]);
        addCycler(act.getString(R.string.screensaver), Prefs.aerialSaver(act, mode) ? act.getString(R.string.with_data, saverText) : saverText, Prefs.SAVER, dir -> {
            int idx = Math.max(0, modes.indexOf(Prefs.saver(act)));
            String next = modes.get(Compat.mod(idx + dir, modes.size()));
            int guard = 0;
            while (android.os.Build.VERSION.SDK_INT < 24 && next.startsWith("aerial") && guard++ < modes.size()) {
                idx = modes.indexOf(next);
                next = modes.get(Compat.mod(idx + dir, modes.size()));
            }
            Prefs.of(act).edit().putString(Prefs.SAVER, next).apply();
            if (next.startsWith("aerial")) host.hud(R.drawable.ic_info, act.getString(R.string.aerials_use_data));
            host.applied("saver");
            build();
            focusTag(Prefs.SAVER);
        });
    }

    private String screensaverSummary() {
        String mode = Prefs.saver(act);
        int idx = Math.max(0, java.util.Arrays.asList(Prefs.SAVERS).indexOf(mode));
        String modeName = act.getString(Prefs.SAVER_NAMES[idx]);
        if (mode.equals("off")) return modeName;
        return act.getString(Ambient.chosen(act) ? R.string.saver_status_on : R.string.saver_status_off, modeName);
    }

    private void openDrop(String targetTag) {
        String from = page;
        if ("actions".equals(from) || "bedtime".equals(from) || "wallpaper".equals(from)) dropFrom = from;
        else if (!"drop".equals(from) && !"photos".equals(from)) dropFrom = null;
        disarm();
        page = "drop";
        rows.removeCallbacks(stopDropIdle);
        if (keepDrop && drop != null && dropCard != null) {
            if (dropCard.getParent() instanceof ViewGroup) ((ViewGroup) dropCard.getParent()).removeView(dropCard);
            build();
            if (targetTag == null || !focusTag(targetTag)) focusTag(Prefs.MINE_ONLY);
            return;
        }
        stopDropNow();
        keepDrop = true;
        drop = new Drop(act, new Drop.Listener() {
            @Override
            public void onProgress(String name, long done, long total, int index, int count) {
                dropTitle.setText(count > 1 ? act.getString(R.string.receiving_n_of_m, index + 1, count) : act.getString(R.string.receiving_name, shorten(name)));
                dropSub.setText(Math.round(100f * done / total) + "%  ·  " + act.getString(R.string.x_of_y, mb(done), mb(total)));
                dropMeter.setVisibility(View.VISIBLE);
                dropMeter.set(done / (float) total);
            }

            @Override
            public void onAdded(JSONObject e, int index, int count) {
                host.backdrop().show(e.optString("path"));
                dropTitle.setText(act.getString(R.string.name_is_on_your_wall, e.optString("place")));
                int n = Mine.count(act);
                dropSub.setText(index + 1 < count ? act.getString(R.string.more_on_the_way) : act.getResources().getQuantityString(R.plurals.n_photos_from_your_phone, n, n));
                if (index + 1 >= count) dropMeter.setVisibility(View.INVISIBLE);
                thumb(e.optString("id"));
                if (isOpen() && (page.equals("drop") || page.equals("wallpaper") || page.equals("photos"))) build();
            }

            @Override
            public void onFailed(String name, String why) {
                dropTitle.setText(act.getString(R.string.couldnt_add, shorten(name)));
                dropSub.setText(why);
                dropMeter.setVisibility(View.INVISIBLE);
            }

            @Override
            public void onChanged() {
                host.applied("photos");
                // a photo removed from the phone leaves the card here too
                for (int i = dropThumbs.getChildCount() - 1; i >= 0; i--) {
                    Object id = dropThumbs.getChildAt(i).getTag();
                    if (id instanceof String && !Mine.thumb(act, (String) id).isFile()) dropThumbs.removeViewAt(i);
                }
                int n = Mine.count(act);
                dropTitle.setText(n == 0 ? act.getString(R.string.waiting_for_your_phone) : act.getString(R.string.removed_from_your_wall));
                dropSub.setText(n == 0 ? act.getString(R.string.same_wi_fi_no_app) : act.getResources().getQuantityString(R.plurals.n_photos_from_your_phone, n, n));
                if (isOpen() && (page.equals("drop") || page.equals("wallpaper") || page.equals("photos"))) {
                    if (page.equals("photos") && n == 0) back();
                    else build();
                }
            }

            @Override
            public boolean onType(String text) {
                touchDropIdle();
                if (dropTitle != null && isOpen() && page.equals("drop")) {
                    dropTitle.setText(act.getString(R.string.typed_from_your_phone));
                    dropSub.setText(act.getString(R.string.quoted, shorten(text)));
                }
                return host.type(text);
            }

            @Override
            public void onApk(String name) {
                dropTitle.setText(act.getString(R.string.install_name_q, shorten(name.replaceFirst("(?i)\\.apk$", ""))));
                dropSub.setText(act.getString(R.string.confirm_on_the_tv_to));
                dropMeter.setVisibility(View.INVISIBLE);
            }

            @Override
            public void onShut() {
                // the page closed itself: said here, or the phone just stops reaching the TV
                keepDrop = false;
                dropTitle.setText(act.getString(R.string.drop_shut));
                dropSub.setText(act.getString(R.string.drop_shut_new_code));
                dropMeter.setVisibility(View.INVISIBLE);
            }

            @Override
            public void onLayoutChanged() {
                touchDropIdle();
                host.applied("apps");
                host.applied("widgets");
                if (isOpen() && (page.equals("apps") || page.equals("widgets"))) {
                    build();
                } else if (dropTitle != null && isOpen() && page.equals("drop")) {
                    dropTitle.setText(act.getString(R.string.home_screen));
                    if (dropSub != null) dropSub.setText(act.getString(R.string.your_apps_are_arranged));
                }
                host.hud(R.drawable.ic_check, act.getString(R.string.home_screen));
            }

            @Override
            public void onActionsChanged() {
                touchDropIdle();
                host.applied("actions");
                if (isOpen() && (page.equals("actions") || atRoot() && group == Group.REMOTE)) {
                    build();
                } else if (dropTitle != null && isOpen() && page.equals("drop")) {
                    dropTitle.setText(act.getString(R.string.quick_actions));
                    if (dropSub != null) {
                        dropSub.setText(act.getString(QuickActions.gameModeOn(act) ? R.string.game_mode_on : R.string.quick_actions_sub));
                    }
                }
            }

            @Override
            public void onScheduleChanged() {
                touchDropIdle();
                host.applied("schedule");
                if (isOpen() && (page.equals("bedtime") || page.equals("profiles"))) {
                    build();
                } else if (dropTitle != null && isOpen() && page.equals("drop")) {
                    dropTitle.setText(act.getString(R.string.bedtime_schedule));
                    if (dropSub != null) dropSub.setText(Bedtime.summary(act));
                }
            }

            @Override
            public void onScreensaverChanged(boolean sourcesChanged, boolean blackChanged) {
                touchDropIdle();
                host.applied("saver");
                host.applied("tvos_wall");
                if (sourcesChanged) host.applied("sources");
                else if (blackChanged) host.applied("photos");
                if (isOpen() && (page.equals("wallpaper") || page.equals("screensaver") || page.equals("sources"))) {
                    build();
                } else if (dropTitle != null && isOpen() && page.equals("drop")) {
                    dropTitle.setText(act.getString(R.string.screensaver_section));
                    if (dropSub != null) dropSub.setText(screensaverSummary());
                }
            }

            @Override
            public boolean onRemoteAction(String action, JSONObject payload) {
                touchDropIdle();
                return host.remoteAction(action, payload);
            }
        });
        dropCard = dropCard(drop.start());
        build();
        if (targetTag == null || !focusTag(targetTag)) focusTag(Prefs.MINE_ONLY);
    }

    private void stopDrop() {
        if (keepDrop && drop != null) {
            rows.removeCallbacks(stopDropIdle);
            rows.postDelayed(stopDropIdle, 10 * 60_000L);
            return;
        }
        stopDropNow();
    }

    /** Settings is going away for good (a profile switch, Aura closing): no phone page stays open. */
    void shutDrop() {
        if (rows == null) return;
        stopDropNow();
        sourcesPending = false;
        rows.removeCallbacks(sourcesLater);
        rows.removeCallbacks(picksLater);
        rows.removeCallbacks(installerSilent);
        if (approvalPoll != null) {
            rows.removeCallbacks(approvalPoll);
            approvalPoll = null;
        }
        if (teachTimeout != null) {
            rows.removeCallbacks(teachTimeout);
            teachTimeout = null;
        }
        if (thumbReader != null) {
            thumbReader.shutdownNow();
            thumbReader = null;
        }
        thumbsReading.clear();
    }

    private void stopDropNow() {
        keepDrop = false;
        rows.removeCallbacks(stopDropIdle);
        dropCard = null;
        if (drop != null) drop.stop();
        drop = null;
    }

    /** The code to scan beside what's happening: waiting, a progress bar, then what just arrived. */
    private View dropCard(String url) {
        LinearLayout card = new LinearLayout(act);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(2), 0, 0, 0);
        Qr qr = url != null ? Qr.tryEncode(url) : null;
        View code = qr != null ? new Code(act, qr) : new View(act);
        card.addView(code, new LinearLayout.LayoutParams(Ui.dp(184), Ui.dp(184)));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView kicker = Ui.caps(act, 7.5f, 0x99FFFFFF, 0.28f);
        kicker.setText(url != null ? act.getString(R.string.scan_with_your_camera) : act.getString(R.string.not_connected));
        col.addView(kicker);
        TextView addr = Ui.text(act, 11.5f, Ui.medium, 0x8CFFFFFF);
        addr.setText(url != null ? act.getString(R.string.or_open, url.replaceFirst("^http://", "")) : act.getString(R.string.connect_the_tv_to_wi));
        addr.setSingleLine(false);
        addr.setMaxLines(2);
        col.addView(addr, lp(0, 6));
        dropTitle = Ui.text(act, 15, Ui.semibold, 0xFFFFFFFF);
        dropTitle.setEllipsize(TextUtils.TruncateAt.END);
        dropTitle.setText(url != null ? act.getString(R.string.waiting_for_your_phone) : act.getString(R.string.no_network));
        col.addView(dropTitle, lp(0, 22));
        dropSub = Ui.text(act, 12, Ui.regular, 0xA6FFFFFF);
        dropSub.setEllipsize(TextUtils.TruncateAt.END);
        dropSub.setText(url != null ? act.getString(R.string.same_wi_fi_no_app) : "");
        col.addView(dropSub, lp(0, 6));
        dropMeter = new HomeActivity.Meter(act);
        dropMeter.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(4));
        ml.topMargin = Ui.dp(10);
        col.addView(dropMeter, ml);
        dropThumbs = new LinearLayout(act);
        col.addView(dropThumbs, lp(0, 12));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cl.leftMargin = Ui.dp(20);
        card.addView(col, cl);
        return card;
    }

    /** The newest arrivals, three at most, newest on the left. */
    private void thumb(String id) {
        android.graphics.Bitmap b = Mine.smallThumb(act, id);
        if (b == null) return;
        android.widget.ImageView iv = new android.widget.ImageView(act);
        iv.setTag(id);
        iv.setImageBitmap(b);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(8));
            }
        });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Ui.dp(64), Ui.dp(36));
        l.rightMargin = Ui.dp(8);
        dropThumbs.addView(iv, 0, l);
        while (dropThumbs.getChildCount() > 3) dropThumbs.removeViewAt(3);
        if (Ui.calm()) {
            iv.setAlpha(1f);
            iv.setTranslationY(0f);
        } else {
            iv.setAlpha(0f);
            iv.setTranslationY(Ui.dp(8));
            iv.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(Ui.EMPHASIZED).start();
        }
    }

    private String shorten(String name) {
        String n = name == null || name.isEmpty() ? act.getString(R.string.a_photo) : name;
        return n.length() > 24 ? n.substring(0, 21) + "…" : n;
    }

    private String mb(long bytes) {
        return android.text.format.Formatter.formatShortFileSize(act, bytes);
    }

    /** A QR code drawn dark on a white card with its quiet zone, crisp at any size. */
    static final class Code extends View {
        private final Qr qr;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private int built = -1;

        Code(android.content.Context c, Qr q) {
            super(c);
            qr = q;
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = Math.min(getWidth(), getHeight());
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(0, 0, w, w, Ui.dpf(18), Ui.dpf(18), p);
            if (built != (int) w) {
                built = (int) w;
                path.reset();
                // a quiet zone of three modules on each side, whole pixels per module so edges stay sharp
                int quiet = 3, cells = qr.size + quiet * 2;
                float m = (float) Math.floor(w / cells), off = (w - m * qr.size) / 2f;
                for (int y = 0; y < qr.size; y++) {
                    for (int x = 0; x < qr.size; x++) {
                        if (qr.at(x, y)) path.addRect(off + x * m, off + y * m, off + (x + 1) * m, off + (y + 1) * m,
                                android.graphics.Path.Direction.CW);
                    }
                }
            }
            p.setColor(0xFF0B0E16);
            p.setAntiAlias(false);
            c.drawPath(path, p);
            p.setAntiAlias(true);
        }
    }

    private String focusedTag() {
        View f = rows.getFocusedChild();
        Object t = f != null && f.isFocused() ? f.getTag() : null;
        return t instanceof String ? (String) t : null;
    }

    /** One choice: its name on the left, its value on the right; OK changes it. */
    private void add(String label, String value, String tag, Runnable run) {
        add(label, value, tag, null, run);
    }

    private static final int EDGE = 34;

    /** Updates the slider only when layout or scroll offset actually changes (0 idle frames). */
    private void syncRail() {
        if (rail == null || scroll == null || rows == null) return;
        int vh = scroll.getHeight();
        int ch = rows.getHeight() + scroll.getPaddingTop() + scroll.getPaddingBottom();
        int max = ch - vh;
        if (vh <= 0 || max <= 0) {
            rail.update(0f, 1f, false);
            return;
        }
        float frac = Ui.clamp(scroll.getScrollY() / (float) max, 0f, 1f);
        float span = Ui.clamp(vh / (float) ch, 0.12f, 1f);
        rail.update(frac, span, true);
    }

    /** The slider beside a list longer than its pane: where you are, and that there is more. Hidden when the list fits without scrolling. */
    static final class ScrollRail extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float frac, span = 1f;
        private boolean shown;

        ScrollRail(android.content.Context c) {
            super(c);
        }

        void update(float f, float s, boolean show) {
            if (!show) {
                if (shown || getVisibility() != View.INVISIBLE) {
                    shown = false;
                    setVisibility(View.INVISIBLE);
                }
                return;
            }
            boolean changed = !shown || Math.abs(f - frac) > 1e-4f || Math.abs(s - span) > 1e-4f;
            if (!shown || getVisibility() != View.VISIBLE) {
                shown = true;
                setVisibility(View.VISIBLE);
            }
            if (changed) {
                frac = f;
                span = s;
                invalidate();
            }
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float r = w * 0.5f;
            p.setColor(0x1FFFFFFF);
            c.drawRoundRect(0f, 0f, w, h, r, r, p);
            float th = Math.min(h, Math.max(Ui.dpf(24), h * span));
            float ty = (h - th) * frac;
            p.setColor(0xD9FFFFFF);
            c.drawRoundRect(0f, ty, w, ty + th, r, r, p);
        }
    }

    /** Shows the setup prompt while the TV still needs a connection. */
    private void addSetupCard() {
        final int accent = 0xFF2F7BFF, deep = 0xFF1747C8;
        Pad p = new Pad(act, null, 22, 0f);
        p.quickFocus();
        p.plainColor = 0x1FFFFFFF;
        p.edgeLight = true;
        p.focusScale = 1.03f;
        p.setTag("tv");
        // a wash of its colour from the left, at rest; it gives way to the white of focus
        android.graphics.drawable.GradientDrawable wash = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{Ui.alpha(accent, 0.30f), Ui.alpha(accent, 0.08f), 0x00000000});
        wash.setCornerRadius(Ui.dpf(22));
        View washView = new View(act);
        washView.setBackground(wash);
        p.addView(washView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), 0, Ui.dp(16), 0);
        // its icon on a tile of its own colour, light at the top to deep at the foot, as tvOS Settings draws them
        FrameLayout tile = new FrameLayout(act);
        android.graphics.drawable.GradientDrawable tileBg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Ui.mix(accent, 0xFFFFFFFF, 0.18f), deep});
        tileBg.setCornerRadius(Ui.dpf(12));
        tile.setBackground(tileBg);
        android.widget.ImageView glyph = new android.widget.ImageView(act);
        glyph.setImageResource(R.drawable.ic_bolt);
        glyph.setColorFilter(0xFFFFFFFF);
        tile.addView(glyph, new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.CENTER));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(44), Ui.dp(44));
        tl.rightMargin = Ui.dp(14);
        r.addView(tile, tl);
        LinearLayout text = new LinearLayout(act);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView name = p.tint(Ui.text(act, 15, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(act.getString(R.string.set_up_on_this_tv));
        text.addView(name);
        TextView sub = p.tint(Ui.text(act, 11, Ui.regular, 0xFFFFFFFF), 0.62f);
        sub.setSingleLine(false);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setLineSpacing(Ui.dpf(1.5f), 1f);
        sub.setText(act.getString(R.string.setup_card_todo));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(3);
        text.addView(sub, sl);
        r.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView pill = Ui.text(act, 11.5f, Ui.semibold, 0xFF15171B);
        pill.setText(act.getString(R.string.setup_card_start));
        final android.graphics.drawable.GradientDrawable pillBg = new android.graphics.drawable.GradientDrawable();
        pillBg.setCornerRadius(Ui.dpf(999));
        pillBg.setColor(0xFFFFFFFF);
        pill.setBackground(pillBg);
        pill.setPadding(Ui.dp(14), Ui.dp(6), Ui.dp(14), Ui.dp(6));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.leftMargin = Ui.dp(12);
        r.addView(pill, pl);
        p.fillListener = f -> {
            washView.setAlpha(1f - f);
            pillBg.setColor(Ui.mix(0xFFFFFFFF, accent, f));
            pill.setTextColor(Ui.mix(0xFF15171B, 0xFFFFFFFF, f));
        };
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = () -> go("tv");
        p.setOnFocusChangeListener((v, has) -> {
            if (has) explain("tv");
        });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(Ui.textScale > 1.05f ? 84 : 74));
        l.topMargin = Ui.dp(4);
        l.bottomMargin = Ui.dp(8);
        rows.addView(p, l);
    }

    /**
     * The Photos page reads thumbnails only for the rows on screen and half a screen either side, one
     * at a time behind the screen; a row further off keeps its blank until it comes near. Decoding
     * every photo as the page was drawn held sixty full-size thumbnails, and as many threads.
     */
    private void wantThumbs() {
        if (scroll == null || rows == null || !page.equals("photos") || !isOpen()) return;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View r = rows.getChildAt(i);
            Object tag = r.getTag();
            if (!(tag instanceof String) || !((String) tag).startsWith("p:") || !near(r)) continue;
            String id = ((String) tag).substring(2);
            if (thumbs.get(id) == null) readThumb(id);
        }
    }

    private boolean near(View row) {
        int h = scroll.getHeight(), y = scroll.getScrollY() - rows.getTop();
        return row.getBottom() >= y - h / 2 && row.getTop() <= y + h + h / 2;
    }

    private final java.util.Set<String> thumbsReading = new java.util.HashSet<>();
    private java.util.concurrent.ExecutorService thumbReader;

    private void readThumb(String id) {
        if (!thumbsReading.add(id)) return;
        if (thumbReader == null || thumbReader.isShutdown()) thumbReader = Compat.background("photo-thumbs", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        final android.content.Context app = act.getApplicationContext();
        thumbReader.execute(() -> {
            final android.graphics.Bitmap read = Mine.smallThumb(app, id);
            act.runOnUiThread(() -> {
                thumbsReading.remove(id);
                if (act.isDestroyed()) return;
                View row = rows.findViewWithTag("p:" + id);
                // scrolled far past while it was read: kept, it would push out a picture on screen
                if (read == null || !isOpen() || !page.equals("photos") || row == null || !near(row)) return;
                thumbs.put(id, read);
                View iv = row.findViewWithTag("thumb");
                if (iv instanceof android.widget.ImageView) ((android.widget.ImageView) iv).setImageBitmap(read);
            });
        });
    }

    // ---- detail page icons and grouped options -------------------------------------------------

    private static final int BLUE = 0xFF2F7BFF, TEAL = 0xFF34AADC, INDIGO = 0xFF5E5CE6,
            ORANGE = 0xFFFF9F0A, GREEN = 0xFF30D158, GREY = 0xFF8E8E93;
    /** Detail page name → the glyph and colour beside its title. */
    private static final java.util.Map<String, int[]> ICONS = new java.util.HashMap<>();

    static {
        icon(BLUE, R.drawable.ic_bolt, "tv");
        icon(GREEN, R.drawable.ic_home, "role");
        icon(BLUE, R.drawable.ic_person, "profiles");
        icon(TEAL, R.drawable.ic_photo, "wallpaper", "sources", "unsplashphone", "fanartphone", "art");
        icon(INDIGO, R.drawable.ic_sparkle, "screensaver");
        icon(INDIGO, R.drawable.ic_phone, "drop", "photos");
        icon(TEAL, R.drawable.ic_phone, "companion");
        icon(BLUE, R.drawable.ic_widgets, "widgets");
        icon(TEAL, R.drawable.ic_apps, "cats", "cat");
        icon(GREY, R.drawable.ic_hide, "apps");
        icon(ORANGE, R.drawable.ic_star, "picks", "genres", "tmdbphone", "tmdbauth");
        icon(GREEN, R.drawable.ic_shield, "shield");
        icon(GREEN, R.drawable.ic_sparkle, "debloat");
        icon(BLUE, R.drawable.ic_wifi, "pair");
        icon(ORANGE, R.drawable.ic_bolt, "actions", "keys");
        icon(INDIGO, R.drawable.ic_box, "backup");
        icon(ORANGE, R.drawable.ic_info, "trouble");
        icon(BLUE, R.drawable.ic_download, "updates");
        icon(TEAL, R.drawable.ic_tune, "a11y");
        icon(INDIGO, R.drawable.ic_moon, "bedtime");
    }

    private static void icon(int color, int res, String... tags) {
        for (String t : tags) ICONS.put(t, new int[]{res, color});
    }

    private FrameLayout hero;
    private android.graphics.drawable.GradientDrawable heroBg;
    private android.widget.ImageView heroGlyph;
    private int[] heroShown;

    /** The large icon beside the list shows {@code tag}'s; one with none of its own keeps what was there. */
    private void hero(String tag) {
        int[] ic = ICONS.get(tag);
        hero.setVisibility(ic == null ? View.GONE : View.VISIBLE);
        if (ic == null || ic == heroShown) return;
        boolean first = heroShown == null;
        heroShown = ic;
        heroBg.setColors(new int[]{Ui.alpha(Horizon.accent(), .24f), 0x12273b4b});
        heroBg.setStroke(Ui.hair(), Ui.alpha(Horizon.accent(), .26f));
        heroGlyph.setImageResource(ic[0]);
        heroGlyph.setColorFilter(Horizon.accent());
        if (Ui.calm() || first || !isOpen()) return;
        // HIGH: the new icon settles in from a touch smaller, its glyph fading up
        hero.animate().cancel();
        hero.setScaleX(0.9f);
        hero.setScaleY(0.9f);
        hero.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(Ui.CTRL_POP_CURVE).start();
        heroGlyph.animate().cancel();
        heroGlyph.setAlpha(0.2f);
        heroGlyph.animate().alpha(1f).setDuration(180).setInterpolator(Ui.SOFT).start();
    }

    /** A row that sits on a card (a choice); cards, QR codes and the like stand alone. */
    private static boolean onCard(View v) {
        return v != null && v.getBackground() instanceof Segment;
    }

    /** An icon tile's colours: light at the top to deep at the foot, as tvOS Settings draws them. */
    private static int[] shade(int color) {
        return new int[]{Ui.mix(color, 0xFFFFFFFF, 0.15f), Ui.mix(color, 0xFF000000, 0.25f)};
    }

    /**
     * Each run of rows between two labels is one card: the first rounded at the top, the last at the
     * foot, a hairline between each two. A row in focus lifts off it white, as tvOS Settings does.
     */
    private void regroup() {
        Segment last = null;
        boolean first = true;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View v = rows.getChildAt(i);
            if (v.getVisibility() == View.GONE) continue;
            Segment next = onCard(v) ? (Segment) v.getBackground() : null;
            if (last != null) last.set(first, next == null);
            first = last == null;
            last = next;
        }
        if (last != null) last.set(first, true);
    }

    /** A row's share of its card: rounded where the card begins or ends, a hairline under it otherwise. */
    static final class Segment extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint fill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG),
                hair = new android.graphics.Paint();
        private final android.graphics.RectF box = new android.graphics.RectF();
        private static final int FILL = 0x0affffff, HAIR = 0x16ffffff;
        private boolean top = true, bottom = true;

        Segment() {
            fill.setColor(FILL);
            hair.setColor(HAIR);
        }

        void set(boolean top, boolean bottom) {
            if (top == this.top && bottom == this.bottom) return;
            this.top = top;
            this.bottom = bottom;
            onBoundsChange(getBounds());
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(android.graphics.Rect b) {
            box.set(b);
        }

        @Override
        public void draw(android.graphics.Canvas c) {
            if (!top && !bottom) {
                c.drawRect(box, fill);
            } else {
                float r = (float) Math.min(Math.round(Ui.dpf(16)), Math.floor(Math.min(box.width(), box.height()) * 0.5f));
                if (top && bottom) {
                    c.drawRoundRect(box, r, r, fill);
                } else if (top) {
                    // clipped round-rect top strip + flat bottom strip: avoids drawPath on Mali-400/450 with zero alpha double-blend
                    float split = box.top + r;
                    c.save();
                    c.clipRect(box.left, box.top, box.right, split);
                    c.drawRoundRect(box.left, box.top, box.right, box.top + 2f * r, r, r, fill);
                    c.restore();
                    if (split < box.bottom) c.drawRect(box.left, split, box.right, box.bottom, fill);
                } else {
                    float split = box.bottom - r;
                    if (split > box.top) c.drawRect(box.left, box.top, box.right, split, fill);
                    c.save();
                    c.clipRect(box.left, split, box.right, box.bottom);
                    c.drawRoundRect(box.left, box.bottom - 2f * r, box.right, box.bottom, r, r, fill);
                    c.restore();
                }
            }
            if (!bottom) {
                android.graphics.Rect b = getBounds();
                c.drawRect(b.left + Ui.dp(16), b.bottom - Math.max(1, Ui.hair()), b.right - Ui.dp(16), b.bottom, hair);
            }
        }

        /** A row beside its line is lit by {@code f}, 0 to 1: the line goes, the card stays whole under the pill. */
        void lit(float f) {
            hair.setAlpha(Math.round((HAIR >>> 24) * (1f - f)));
            invalidateSelf();
        }

        @Override
        public void setAlpha(int a) {
            fill.setAlpha(Math.round((FILL >>> 24) * a / 255f));
            hair.setAlpha(Math.round((HAIR >>> 24) * a / 255f));
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter f) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** On or off, as a switch: green when on. Its off track darkens as the row it's in lights white. */
    static final class Switch extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private boolean on;
        private float lit;

        Switch(android.content.Context c, boolean on) {
            super(c);
            this.on = on;
            setTag("switch");
        }

        void lit(float f) {
            lit = f;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f;
            p.setColor(on ? Ui.mix(Horizon.accent(), 0xff28485b, lit) : Ui.mix(0x42ffffff, 0x4115171B, lit));
            c.drawRoundRect(0, 0, w, h, r, r, p);
            p.setColor(on ? Ui.mix(AuraVista.INK, 0xffffffff, lit) : 0xffffffff);
            float k = r - Ui.dpf(2.6f);
            c.drawCircle(on ? w - r : r, r, k, p);
        }
    }

    private static final java.util.Set<String> NAV_TAGS = new java.util.HashSet<>(java.util.Arrays.asList(
            HomeShortcut.KEY, "myshows", "role", "wallpaper", "screensaver", "shield", "apps", "hidden", "cats", "widgets", "a11y", "actions",
            "bedtime", "profiles", "companion", "drop", "backup", "trouble", "updates", "debloat",
            "tv", "keys", "sources", "picks", "genres", "pk:genres", "pk:phone", "android",
            "pair:dev", "dns:wifi", "adb:pair", "adb:dev", "adb:xray", "photos", "src:unsplash",
            "src:key", "companion_actions", "bt_phone", "u:downloader", "wall:photos", "wall:saver", "saver:use"
    ));

    private static boolean isNavTag(String tag) {
        return tag != null && (NAV_TAGS.contains(tag) || tag.startsWith("cat:"));
    }

    private boolean isArmedConfirm(String value) {
        if (value == null || value.isEmpty()) return false;
        return value.equals(act.getString(R.string.press_ok_again))
                || value.equals(act.getString(R.string.press_ok_again_to_remove))
                || value.equals(act.getString(R.string.press_ok_again_to_sign));
    }

    private void add(String label, String value, String tag, android.graphics.Bitmap thumb, Runnable run) {
        add(label, value, tag, thumb, run, null);
    }

    /** Short binary presets fit side by side; longer choices get arrows around their current value. */
    private void preset(LinearLayout row, Pad pad, String current, int textId) {
        String text = act.getString(textId);
        boolean selected = text.equals(current);
        TextView option = Ui.text(act, 12.5f, Ui.semibold, Ui.IVORY);
        option.setText(text);
        option.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        option.setPadding(Ui.dp(10), Ui.dp(5), Ui.dp(10), Ui.dp(5));
        if (selected) {
            android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
            fill.setColor(Ui.mix(0xff152037, Horizon.accent(), .20f));
            fill.setCornerRadius(Ui.dpf(13));
            option.setTextColor(0xfff6faff);
            option.setBackground(fill);
        } else pad.tint(option, .73f);
        option.setOnClickListener(v -> {
            if (!selected) pad.performClick();
        });
        option.setFocusable(false);
        row.addView(option);
    }

    private void stepArrow(LinearLayout row, Pad pad, String tag, int direction) {
        android.widget.ImageView arrow = pad.tint(ControlCenter.icon(act, R.drawable.ic_chevron), .78f);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (direction < 0) arrow.setScaleX(-1f);
        arrow.setPadding(Ui.dp(5), 0, Ui.dp(5), 0);
        arrow.setOnClickListener(v -> {
            Stepper stepper = steppers.get(tag);
            if (stepper != null) {
                pad.requestFocusFromTouch();
                stepper.step(direction);
            }
        });
        arrow.setFocusable(false);
        row.addView(arrow, new LinearLayout.LayoutParams(Ui.dp(26), ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** What a switch already says by itself. */
    private static final int[] SAID = {R.string.on, R.string.off, R.string.shown, R.string.hidden, R.string.hidden_clean};

    /** {@code sw}, when not null: the row is a switch, on or off. */
    private void add(String label, String value, String tag, android.graphics.Bitmap thumb, Runnable run, Boolean sw) {
        String val = value != null ? value : "";
        final Switch switchView = sw != null ? new Switch(act, sw) : null;
        Pad p = new Pad(act, null, 12, 0f) {
            @Override
            public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                if (switchView == null) return;
                info.setClassName(android.widget.Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(switchView.on);
            }
        };
        // at rest the card behind it shows through; focused, a white pill lights inside the card, its
        // corners running with the card's own (16 less the 4 it stands in)
        p.inset(4);
        p.quickFocus();
        p.plainColor = 0;
        p.edgeLight = Ui.highContrast;
        p.focusScale = 1f;
        p.setTag(tag);
        final Segment card = new Segment();
        p.setBackground(card);
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        boolean picture = thumb != null || tag.startsWith("p:");
        boolean step = steppers.containsKey(tag);
        boolean presets = !Ui.isCompact() && ("layout".equals(tag) || Prefs.HOME_APPEARANCE.equals(tag));
        r.setPadding(Ui.dp(picture ? 6 : 16), 0, Ui.dp(step && !presets ? 8 : 16), 0);
        if (picture) {
            android.widget.ImageView iv = new android.widget.ImageView(act);
            iv.setTag("thumb");
            if (thumb != null) iv.setImageBitmap(thumb);
            iv.setBackgroundColor(0x14FFFFFF);
            iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(7));
                }
            });
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(28));
            tl.rightMargin = Ui.dp(12);
            r.addView(iv, tl);
        }
        TextView name = p.tint(Ui.text(act, 15, Ui.medium, 0xFFFFFFFF), 1f);
        name.setText(label);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(0, 0, Ui.dp(6), 0);
        Ui.shrinkToWidth(name, 11f);
        r.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // a switch says On or Off by itself: the word only stays when it says more ("On · DLNA")
        boolean plain = false;
        if (sw != null) for (int word : SAID) plain |= val.equals(act.getString(word));
        final boolean armed = isArmedConfirm(val);
        final TextView armedValue;
        if (step && !presets) stepArrow(r, p, tag, -1);
        if (presets) {
            boolean layout = "layout".equals(tag);
            preset(r, p, val, layout ? R.string.settings_style_aura : R.string.home_appearance_dark);
            preset(r, p, val, layout ? R.string.settings_style_tvos : R.string.home_appearance_light);
            armedValue = null;
        } else if (!val.isEmpty() && !plain) {
            TextView v;
            if (armed) {
                v = Ui.text(act, 12, Ui.semibold, 0xFFFF5E57);
                armedValue = v;
            } else {
                v = p.tint(Ui.text(act, 13, Ui.medium, 0xFFFFFFFF), 0.79f);
                armedValue = null;
            }
            Ui.tabular(v);
            v.setTag("value");
            v.setText(val);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setMaxWidth(Math.min(Ui.dp(sw != null ? 142 : 208), right.getLayoutParams().width * 2 / 5));
            Ui.shrinkToWidth(v, 10f);
            r.addView(v);
        } else {
            armedValue = null;
        }
        if (switchView != null) {
            switchView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams swl = new LinearLayout.LayoutParams(Ui.dp(36), Ui.dp(21));
            swl.leftMargin = Ui.dp(10);
            r.addView(switchView, swl);
        } else if (!step && isNavTag(tag)) {
            android.widget.ImageView chev = p.tint(ControlCenter.icon(act, R.drawable.ic_chevron), 0.8f);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16));
            cl.leftMargin = Ui.dp(9);
            r.addView(chev, cl);
        }
        if (step && !presets) stepArrow(r, p, tag, 1);
        if (step) p.setContentDescription(val.isEmpty() ? label : label + ", " + val);
        // lit, the lines over and under it go, and armed destructive text shifts from coral to crimson
        p.fillListener = f -> {
            card.lit(f);
            int at = rows.indexOfChild(p);
            View over = at > 0 ? rows.getChildAt(at - 1) : null;
            if (onCard(over) && !over.isFocused()) ((Segment) over.getBackground()).lit(f);
            if (switchView != null) switchView.lit(f);
            if (armedValue != null) armedValue.setTextColor(Ui.mix(0xFFFF5E57, 0xFFC92A2A, f));
        };
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = run;
        p.setOnFocusChangeListener((v, has) -> {
            if (has) explain(tag);
        });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(Ui.textScale > 1.05f ? 52 : 43));
        // on a card with the row above it, it sits right under it; the first of a card leaves a gap
        View above = rows.getChildCount() > 0 ? rows.getChildAt(rows.getChildCount() - 1) : null;
        l.topMargin = onCard(above) ? 0 : Ui.dp(4);
        rows.addView(p, l);
    }

    /** A quiet label over a group of rows; never focused, so the remote moves straight past it. */
    private void section(String name) {
        TextView t = Ui.text(act, 12, Ui.semibold, Horizon.accent());
        t.setTag(SECTION_TAG);
        t.setText(name);
        t.setPadding(Ui.dp(16), 0, 0, 0);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        l.topMargin = Ui.dp(rows.getChildCount() == 0 ? 2 : 11);
        l.bottomMargin = Ui.dp(4);
        rows.addView(t, l);
    }

    /** The focused row's sentence and, on Style, the current layout preview. */
    private void explain(String tag) {
        if (atRoot()) {
            lastOption[group.ordinal()] = tag;
            if ("tiles".equals(tag)) {
                showTileChoice();
                return;
            }
            cancelTilePreview();
            categories.guide("layout".equals(tag));
        }
        Integer id = HELP.get(tag);
        String text = "layout".equals(tag) ? act.getString(R.string.settings_style_remote_hint)
                : rowHelp.containsKey(tag) ? rowHelp.get(tag) : id == null ? "" : act.getString(id);
        if (text.isEmpty()) text = act.getString(R.string.settings_controls);
        if (!TextUtils.equals(text, help.getText())) {
            // two lines at its own size; a longer one is set a little smaller, so three still fit
            help.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, helpSize * (text.length() > 138 ? .87f : 1f));
            help.setText(text);
        }
    }

    private static final java.util.Map<String, Integer> HELP = new java.util.HashMap<>();
    /** Sentences for rows made on the fly (each app on Free up memory), by tag. */
    private final java.util.Map<String, String> rowHelp = new java.util.HashMap<>();

    static {
        // Settings
        HELP.put("role", R.string.help_role);
        HELP.put("profiles", R.string.help_profiles);
        HELP.put("wallpaper", R.string.help_wallpaper);
        HELP.put("drop", R.string.help_drop);
        HELP.put("hidden", R.string.help_hidden);
        HELP.put(HomeShortcut.KEY, R.string.help_home_ok);
        HELP.put("myshows", R.string.help_my_shows);
        HELP.put("picks", R.string.help_picks);
        HELP.put(Prefs.WEATHER, R.string.help_weather);
        HELP.put("city", R.string.help_city);
        HELP.put("auto", R.string.help_auto);
        HELP.put("shield", R.string.help_shield);
        HELP.put("anim", R.string.help_anim);
        HELP.put("tv", R.string.help_tv);
        HELP.put("android", R.string.help_android);
        HELP.put("w:forgive", R.string.help_w_forgive);
        HELP.put("wx:unit", R.string.help_wx_unit);
        HELP.put("trouble", R.string.help_trouble);
        HELP.put("backup", R.string.help_backup);
        HELP.put("updates", R.string.help_updates);
        HELP.put("remove", R.string.help_remove);
        // Home screen
        HELP.put(Prefs.HOME_APPEARANCE, R.string.help_home_appearance);
        HELP.put("dockside", R.string.help_dockside);
        HELP.put("grid", R.string.help_grid);
        HELP.put(Prefs.GRID_PAGES, R.string.help_grid_pages);
        HELP.put("names", R.string.help_names);
        HELP.put(Prefs.PARALLAX, R.string.help_parallax);
        HELP.put("onlyapps", R.string.help_onlyapps);
        HELP.put("widgets", R.string.help_widgets);
        HELP.put(Prefs.TOP_SHELF, R.string.help_top_shelf);
        HELP.put(Prefs.PICKS, R.string.help_picks_shown);
        HELP.put(Prefs.WATCH, R.string.help_watch);
        HELP.put(Prefs.INPUT_PREVIEW, R.string.help_input_preview);
        HELP.put("light", R.string.help_light);
        HELP.put("homekeys", R.string.help_homekeys);
        HELP.put("takeover", R.string.help_takeover);
        HELP.put("previews", R.string.help_previews);
        HELP.put("volfix", R.string.held_volume_fix_sub);
        HELP.put("keys", R.string.help_keys);
        // Home screen additions, Accessibility, Quick Actions, Bedtime & Companion
        HELP.put(Prefs.ADAPTIVE_TINT, R.string.adaptive_tint_sub);
        HELP.put("a11y", R.string.accessibility_preset_sub);
        HELP.put("a11y_preset", R.string.accessibility_preset_sub);
        HELP.put(Prefs.LARGE_TEXT, R.string.large_text_sub);
        HELP.put(Prefs.HIGH_CONTRAST, R.string.high_contrast_sub);
        HELP.put(Prefs.REDUCE_MOTION, R.string.reduce_motion_sub);
        HELP.put("actions", R.string.quick_actions_sub);
        HELP.put("gamemode", R.string.game_mode_sub);
        HELP.put("companion_actions", R.string.open_companion_web_sub);
        HELP.put("bedtime", R.string.bedtime_schedule_sub);
        HELP.put("bt_on", R.string.bedtime_schedule_sub);
        HELP.put("bt_time", R.string.bedtime_schedule_sub);
        HELP.put("bt_days", R.string.bedtime_schedule_sub);
        HELP.put("bt_action", R.string.bedtime_schedule_sub);
        HELP.put("bt_wake", R.string.bedtime_schedule_sub);
        HELP.put("bt_phone", R.string.open_companion_web_sub);
        HELP.put("drop:companion", R.string.open_companion_web_sub);
        HELP.put("companion", AuraLink.available ? R.string.help_companion : R.string.companion_coming_soon);
        HELP.put(Prefs.COMPANION, R.string.help_companion);
        HELP.put(Prefs.DLNA, R.string.help_dlna);
        HELP.put("cats", R.string.help_categories);
        HELP.put("night", R.string.help_night_glass);
        HELP.put("comp:night", R.string.help_night_glass);
        HELP.put(Prefs.AERIAL_SLOW, R.string.aerial_slow_sub);
        // Wallpaper & Screensaver
        HELP.put("screensaver", R.string.screensaver_note);
        HELP.put(Prefs.BLACK, R.string.help_wall_mode);
        HELP.put(Prefs.DAILY, R.string.help_wall_daily);
        HELP.put("sources", R.string.help_wall_sources);
        HELP.put("wall:preset", R.string.help_wall_preset);
        HELP.put(Prefs.MOMENTS, R.string.help_wall_moments);
        HELP.put(Prefs.PHOTO_SHARP, R.string.help_wall_sharp);
        HELP.put(Prefs.TVOS_WALL_MODE, R.string.help_wall_tvos);
        HELP.put("wall:photos", R.string.help_wall_photos);
        HELP.put("wall:saver", R.string.screensaver_note);
        HELP.put(Prefs.SAVER, R.string.help_saver_mode);
        HELP.put(Prefs.AERIALS_AUTO, R.string.help_saver_auto_aerials);
        HELP.put(Prefs.SCENE_KIND, R.string.help_saver_kind);
        HELP.put(Prefs.AERIALS_METERED, R.string.help_saver_metered);
        HELP.put(Prefs.SAVER_CLOCK, R.string.help_saver_clock);
        HELP.put(LockNews.MODE, R.string.help_lock_news);
        HELP.put("w:gallery", R.string.help_gallery);
        HELP.put(Prefs.SCENES, R.string.help_saver_music);
        HELP.put(Prefs.BEAT, R.string.help_saver_beat);
        HELP.put("saver:use", R.string.help_saver_use);
        HELP.put("saver:start", R.string.help_saver_start);
        HELP.put("saver:off", R.string.help_saver_off);
        HELP.put("saver:preview", R.string.help_saver_preview);
    }

    // ---- weather city ------------------------------------------------------------------------

    /** A kids' profile waiting for the PIN to be set before it's switched on. */
    private String pinFor;

    private void askPin() {
        inputReturnTag = focusedTag() != null ? focusedTag() : (pinFor != null ? "pr:kids:" + pinFor : "pr:pin");
        inputFor = "pin";
        city.setImeOptions(EditorInfo.IME_ACTION_DONE);
        city.setHint(act.getString(R.string.a_pin_of_4_to));
        city.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        city.setText("");
        city.setVisibility(View.VISIBLE);
        city.requestFocus();
        keyboardFor(city);
    }

    private void setPin(String pin) {
        hideKeyboard();
        city.setVisibility(View.GONE);
        if (!pin.matches("[0-9]{4,8}")) {
            host.hud(R.drawable.ic_info, act.getString(R.string.n_4_to_8_digits));
            build();
            focusReturn(pinFor != null ? "pr:kids:" + pinFor : "pr:pin");
            return;
        }
        Profiles.setPin(act, pin);
        if (pinFor != null) Profiles.setKids(act, pinFor, true);
        host.hud(R.drawable.ic_check, pinFor != null ? act.getString(R.string.kids_profile_on_remember_the) : act.getString(R.string.pin_changed));
        String tag = pinFor != null ? "pr:kids:" + pinFor : "pr:pin";
        pinFor = null;
        inputReturnTag = null;
        build();
        focusTag(tag);
    }

    /** The field again, this time for a new profile's name. */
    private void askProfile() {
        inputReturnTag = focusedTag() != null ? focusedTag() : "pr:add";
        inputFor = "profile";
        city.setImeOptions(EditorInfo.IME_ACTION_DONE);
        city.setHint(act.getString(R.string.a_name_then_ok));
        city.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        city.setText("");
        city.setVisibility(View.VISIBLE);
        city.requestFocus();
        keyboardFor(city);
    }

    private void addProfile(String name) {
        hideKeyboard();
        city.setVisibility(View.GONE);
        if (name.isEmpty()) {
            build();
            focusReturn("pr:add");
            return;
        }
        Profiles.Profile pr = Profiles.add(act, name.length() > 18 ? name.substring(0, 18) : name);
        if (pr == null) {
            host.hud(R.drawable.ic_info, act.getString(R.string.five_profiles_at_most));
            build();
            focusReturn("pr:add");
            return;
        }
        inputReturnTag = null;
        Profiles.use(act, pr.id);
        host.hud(R.drawable.ic_check, act.getString(R.string.hello_name, pr.name) + "  ·  " + act.getString(R.string.a_fresh_home_screen));
        host.applied("profile");
        if (isOpen()) {
            build();
            focusTag("pr:" + pr.id);
        }
    }

    private void askCity() {
        inputReturnTag = focusedTag() != null ? focusedTag() : "city";
        inputFor = "city";
        city.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        city.setHint(act.getString(R.string.type_a_city_then_ok));
        city.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        city.setText("");
        city.setVisibility(View.VISIBLE);
        city.requestFocus();
        keyboardFor(city);
    }

    /** Where the News widget reads from now on; both empty: wherever this TV is. */
    /** News over photo mode and the screensaver: off, from the widget's place, or from its whole country. */
    private void lockNews() {
        if (Profiles.kids(act)) return;
        String mode = LockNews.mode(act);
        addCycler(act.getString(R.string.lock_news), mode.isEmpty() ? act.getString(R.string.off) : News.name(act, mode.equals(LockNews.COUNTRY)), LockNews.MODE, dir -> {
            java.util.List<String> modes = java.util.Arrays.asList(LockNews.modes(act));
            int at = Math.max(0, modes.indexOf(LockNews.mode(act)));
            Prefs.of(act).edit().putString(LockNews.MODE, modes.get(Compat.mod(at + dir, modes.size()))).apply();
            build();
            focusTag(LockNews.MODE);
        });
    }

    private void newsFrom(String country, String region, String tag) {
        Prefs.of(act).edit().putString(News.COUNTRY, country).putString(News.REGION, region).apply();
        newsFrom(tag);
    }

    private void newsFrom(String tag) {
        host.applied("news");
        build();
        focusTag(tag);
    }

    /** Open-Meteo's free geocoder (no key) turns the name into coordinates. */
    private void findCity(String name) {
        hideKeyboard();
        if (name.isEmpty()) {
            city.setVisibility(View.GONE);
            build();
            focusReturn("city");
            return;
        }
        new SafeThread(() -> {
            String found = null;
            try {
                HttpURLConnection con = (HttpURLConnection) new URL("https://geocoding-api.open-meteo.com/v1/search?count=1&name="
                        + URLEncoder.encode(name, "UTF-8")).openConnection();
                con.setConnectTimeout(10_000);
                con.setReadTimeout(10_000);
                try (InputStream in = con.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                    JSONObject r = new JSONObject(s.hasNext() ? s.next() : "{}").getJSONArray("results").getJSONObject(0);
                    found = r.optString("name");
                    Prefs.device(act).edit().putBoolean("geo_manual", true).putFloat("geo_lat", (float) r.getDouble("latitude"))
                            .putFloat("geo_lon", (float) r.getDouble("longitude")).putString("wx_city", found)
                            .putString("geo_country", r.optString("country_code", ""))
                            .putLong("wx_at", 0).apply();
                    Weather.placeSun(act);
                } finally {
                    con.disconnect();
                }
            } catch (Exception ignored) {
            }
            final String f = found;
            act.runOnUiThread(() -> {
                if (act.isDestroyed()) return;
                city.setVisibility(View.GONE);
                host.hud(R.drawable.ic_place, f != null ? act.getString(R.string.weather_now_follows, f) : act.getString(R.string.couldnt_find, name));
                if (f != null) host.applied("weather");
                if (isOpen()) {
                    build();
                    // back on the row it was typed from, not the top of the list
                    focusReturn("city");
                }
            });
        }, "geocode").start();
    }

    private void hideKeyboard() {
        Compat.keyboard(city, false);
    }

    private static LinearLayout.LayoutParams lp(int left, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = Ui.dp(left);
        p.topMargin = Ui.dp(top);
        return p;
    }
}

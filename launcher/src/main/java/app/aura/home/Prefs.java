package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Aura's own choices, all in one place with their defaults. */
final class Prefs {
    /** The Smart Stack's optional cards: new releases from TVmaze's schedule, and suggested apps. */
    static final String STACK_NEW = "set_stack_new", STACK_APPS = "set_stack_apps";
    /** Phones and computers on the network may play on the TV over DLNA ({@link Renderer}). */
    static final String DLNA = "set_dlna";
    /** Aura Companion on the local network ({@link AuraLink}). */
    static final String COMPANION = "set_companion";
    static final String GLASS_TILES = "set_glass_tiles", NAMES_ALWAYS = "set_names_always", STACK_AUTO = "set_stack_auto",
            MOMENTS = "set_moments", PICKS = "set_picks", WEATHER = "set_weather", DAILY = "set_daily", HIDDEN = "set_hidden",
            MINE_ONLY = "set_mine_only", BLACK = "set_black", TOP_SHELF = "set_top_shelf", PARALLAX = "set_parallax",
            FLYOVERS = "set_flyovers", INPUT_PREVIEW = "set_input_preview";
    /**
     * Music scenes: while a song plays and home rests, one of Apple's aerial videos streams behind
     * the player ({@link MusicScene}); beat glow, a light that breathes with the bass. Both wait to be
     * asked for: the videos use the network, the glow reads the TV's sound.
     */
    static final String SCENES = "set_music_scenes", BEAT = "set_beat_glow", SCENE_KIND = "set_scene_kind";
    /** Wallpaper-adaptive glass tint: softly blends the photo's accent into frosted glass (HIGH mode). */
    static final String ADAPTIVE_TINT = "set_adaptive_tint";
    /** Living-room TV accessibility & viewing distance options (all off by default). */
    static final String LARGE_TEXT = "set_large_text", HIGH_CONTRAST = "set_high_contrast", REDUCE_MOTION = "set_reduce_motion";
    /** Recent Spotlight search queries kept per profile. */
    static final String FIND_RECENTS = "find_recents";

    private Prefs() { }

    /** Application context when available so every SharedPreferences call reuses one ContextImpl path cache. */
    static Context app(Context c) {
        Context a = c != null ? c.getApplicationContext() : null;
        return a != null ? a : c;
    }

    /** The settings of the profile in use (see {@link Profiles}). */
    static SharedPreferences of(Context c) {
        return app(c).getSharedPreferences(Profiles.file(c), Context.MODE_PRIVATE);
    }

    /** The settings of profile {@code id}, whichever is in use. */
    static SharedPreferences of(Context c, String id) {
        return app(c).getSharedPreferences(Profiles.file(id), Context.MODE_PRIVATE);
    }

    /** Settings shared by everyone on this TV: updates, Block ads, the weather's location. */
    static SharedPreferences device(Context c) {
        return app(c).getSharedPreferences("aura", Context.MODE_PRIVATE);
    }

    /** Keep stepping held volume buttons inside apps (stored in {@link #device}, on by default). */
    static final String VOLUME_FIX = "volume_fix";

    /**
     * Where the wall's photographs come from, each on or off (Settings → Wallpaper → Photo sources).
     * Every one starts on; Unsplash waits for your own free key (sent from your phone), films and anime for TMDB.
     */
    static final String SRC_SPOTLIGHT = "src_spotlight", SRC_BING = "src_bing", SRC_WIKIMEDIA = "src_wikimedia",
            SRC_WALLHAVEN = "src_wallhaven", SRC_UNSPLASH = "src_unsplash", UNSPLASH_KEY = "unsplash_key",
            SRC_MUSEUM = "src_museum", SRC_NASA = "src_nasa", SRC_EARTHVIEW = "src_earthview",
            SRC_MOVIES = "src_movies", SRC_ANIME = "src_anime", FANART_KEY = "fanart_key",
            AERIAL_SLOW = "set_aerial_slow";

    /**
     * Watch ({@link WatchScreen}): a tile on the home screen that opens films and series to choose
     * from. In beta, so off until it's asked for (Settings, Home screen). Switched on, a tile is all
     * it is until it's opened: its screen is made and the network asked only then. Switched off
     * (Settings, or its tile's own menu) nothing of it is made, read or kept.
     */
    static final String WATCH = "set_watch";

    /** Watch is switched on, and this isn't a kids' profile (nothing vouches for what a shelf holds). */
    static boolean watch(Context c) {
        return on(c, WATCH) && !Profiles.kids(c);
    }

    /** Tonight's pick is switched on, and, as with Watch, this isn't a kids' profile. */
    static boolean picks(Context c) {
        return on(c, PICKS) && !Profiles.kids(c);
    }

    /** Someone on this TV (not a kids' profile) has Tonight's pick on: only then is its pool kept fresh. */
    static boolean picksAnywhere(Context c) {
        for (Profiles.Profile p : Profiles.all(c)) {
            if (!p.kids && on(of(c, p.id), PICKS)) return true;
        }
        return false;
    }

    static boolean on(Context c, String key) {
        return on(of(c), key);
    }

    /** {@code key} in one profile's settings, {@code sp}, with the same defaults. */
    static boolean on(SharedPreferences sp, String key) {
        if (AERIAL_SLOW.equals(key)) return sp.getBoolean(key, false);
        // everything starts on, except always-visible app names, only your own photos and pure black;
        // flyovers download video, so they wait until asked for; the phone link; and live pictures of inputs, which
        // some TVs draw over the whole screen (a soundbar on HDMI: black, with sound); and Watch, in beta
        return sp.getBoolean(key, !NAMES_ALWAYS.equals(key) && !MINE_ONLY.equals(key) && !BLACK.equals(key)
                && !FLYOVERS.equals(key) && !INPUT_PREVIEW.equals(key) && !SCENES.equals(key) && !BEAT.equals(key)
                && !AERIALS_AUTO.equals(key) && !AERIALS_METERED.equals(key) && !PHOTO_SHARP.equals(key) && !WATCH.equals(key)
                // the phone link opens a server on the home Wi-Fi: only for someone who asked for it
                && !COMPANION.equals(key)
                && !LARGE_TEXT.equals(key) && !HIGH_CONTRAST.equals(key) && !REDUCE_MOTION.equals(key));
    }

    /** Whether the Living-room viewing preset (Large text + High-contrast borders + Reduce motion) is fully on. */
    static boolean accessibilityPresetOn(Context c) {
        SharedPreferences sp = of(c);
        return on(sp, LARGE_TEXT) && on(sp, HIGH_CONTRAST) && on(sp, REDUCE_MOTION);
    }

    /** Switches all three Living-room viewing preset flags in one transaction and syncs {@link Ui}. */
    static void setAccessibilityPreset(Context c, boolean on) {
        of(c).edit()
                .putBoolean(LARGE_TEXT, on)
                .putBoolean(HIGH_CONTRAST, on)
                .putBoolean(REDUCE_MOTION, on)
                .apply();
        Ui.syncPrefs(c);
    }

    /** Whether the aerials may stream over a connection Android calls metered (a phone's hotspot, a capped plan). */
    static final String AERIALS_METERED = "set_aerials_metered";
    /** The photograph behind the grid stays nearly sharp while browsing, instead of half-soft. */
    static final String PHOTO_SHARP = "set_photo_sharp";

    static void set(Context c, String key, boolean v) {
        of(c).edit().putBoolean(key, v).apply();
        if (LARGE_TEXT.equals(key) || HIGH_CONTRAST.equals(key) || REDUCE_MOTION.equals(key) || ADAPTIVE_TINT.equals(key)) {
            Ui.syncPrefs(c);
        }
    }

    static final String TILE_STYLE = "set_tile_style";
    static final String[] TILE_STYLES = {"tvos", "aurora", "glass", "original"};
    static final int[] TILE_NAMES = {R.string.tile_apple_tv, R.string.tile_aurora, R.string.tile_glass, R.string.tile_original};
    /** The same, short enough for the welcome's small tiles. */
    static final int[] TILE_SHORT_NAMES = {R.string.tile_apple_tv, R.string.tile_aurora, R.string.tile_glass, R.string.tile_original_short};

    /** Apps a row holds: large tiles, or more of your apps on screen at once, as on tvOS. */
    static final String GRID = "set_grid";
    // Profile-scoped. A missing key is a normal tile, including after a reset.
    static final String SKY_AT = "home_sky_position_v1";
    static final String TILE_SPAN = "home_span_v1:";

    static int tileSpan(SharedPreferences prefs, String pkg) {
        return tileSpan(prefs, pkg, HomeGrid.SMALL);
    }

    static int tileSpan(SharedPreferences prefs, String pkg, int fallback) {
        if (!prefs.contains(TILE_SPAN + pkg)) return fallback;
        try {
            int size = prefs.getInt(TILE_SPAN + pkg, fallback);
            return size == HomeGrid.SMALL || size == HomeGrid.WIDE || size == HomeGrid.LARGE ? size : fallback;
        } catch (ClassCastException invalidBackup) {
            return fallback;
        }
    }

    /** Aura Home's category tab behavior: "tabs" (classic), "clean" (apps-only tabs, Bento kept on Home), or "off" (All Apps drawer only). */
    static final String HOME_TABS = "set_home_tabs";
    static final String[] HOME_TAB_MODES = {"tabs", "clean", "off"};
    static final int[] HOME_TAB_LABELS = {R.string.home_tabs_default, R.string.home_tabs_clean, R.string.home_tabs_off};

    static String homeTabs(Context c) {
        String m = of(c).getString(HOME_TABS, "tabs");
        return "clean".equals(m) || "off".equals(m) ? m : "tabs";
    }

    static void setHomeTabs(Context c, String mode) {
        String clean = "clean".equals(mode) || "off".equals(mode) ? mode : "tabs";
        of(c).edit().putString(HOME_TABS, clean).apply();
    }

    /** Two rows of apps with the rest on pages to the side (on), or one long grid scrolling down. */
    static final String GRID_PAGES = "set_grid_pages";
    static final int[] GRID_COLS = {5, 6, 7};
    static final int[] GRID_NAMES = {R.string.grid_large, R.string.grid_compact, R.string.grid_dense};

    static int gridCols(Context c) {
        int n = of(c).getInt(GRID, 5);
        return n >= 5 && n <= 7 ? n : 5;
    }

    /** How app tiles look; from before there were four, the old glass switch decides. */
    static String tileStyle(Context c) {
        return tileStyle(of(c));
    }

    private static String tileStyle(SharedPreferences sp) {
        String style = sp.getString(TILE_STYLE, null);
        // two looks there were until 8.0.1: each goes to the one nearest it
        if ("vivid".equals(style)) return "original";
        if ("midnight".equals(style)) return "aurora";
        return style != null ? style : defaultTileStyle(sp, layout(sp));
    }

    private static String defaultTileStyle(SharedPreferences sp, String layout) {
        return "tvos".equals(layout) ? "tvos" : sp.contains(GLASS_TILES) && on(sp, GLASS_TILES) ? "glass" : "original";
    }

    /** The screensaver's scene: the photographs, famous quotes over them, or Auto, the two by turns (see Ambient). */
    static final String SAVER = "set_saver";
    static final String[] SAVERS = {"auto", "photos", "sayings", "aerials", "aerial_sayings", "off"};
    static final int[] SAVER_NAMES = {R.string.saver_auto, R.string.photographs, R.string.saver_sayings,
            R.string.saver_aerials, R.string.saver_aerial_quotes, R.string.off};
    /** Apple's aerial videos join Auto's turns (photographs, aerials, quotes over aerials); off, as they stream. */
    static final String AERIALS_AUTO = "set_aerials_auto";
    /** Show the clock, date and weather overlay on the screensaver and Photo Mode (on by default). */
    static final String SAVER_CLOCK = "set_saver_clock";
    /** Signature tvOS home wallpaper mode: Ultra 4K (sharp + cinema dock fade), Live 4K Aerials, or Classic soft focus. */
    static final String TVOS_WALL_MODE = "set_tvos_wall_mode";
    static final String[] TVOS_WALL_MODES = {"ultra", "aerial", "classic"};
    static final int[] TVOS_WALL_NAMES = {R.string.tvos_wall_ultra, R.string.tvos_wall_aerial, R.string.tvos_wall_classic};
    /** Optional pinned favorite wallpaper key (path or asset file) kept until unpinned. */
    static final String WALL_PINNED = "wall_pinned";

    /** Whether a screensaver mode streams aerials (Android 7+, where their safe connection works). */
    static boolean aerialSaver(Context c, String mode) {
        if (android.os.Build.VERSION.SDK_INT < 24) return false;
        return mode.startsWith("aerial") || mode.equals("auto") && on(c, AERIALS_AUTO);
    }

    static boolean saverEnabled(Context c) {
        return !"off".equals(saver(c));
    }

    static String saver(Context c) {
        String s = of(c).getString(SAVER, "auto");
        return java.util.Arrays.asList(SAVERS).contains(s) ? s : "auto";
    }

    static String tvosWallMode(Context c) {
        String m = of(c).getString(TVOS_WALL_MODE, "ultra");
        if ("aerial".equals(m) && android.os.Build.VERSION.SDK_INT < 24) return "ultra";
        return java.util.Arrays.asList(TVOS_WALL_MODES).contains(m) ? m : "ultra";
    }

    static boolean tvosLiveAerial(Context c) {
        return tvos(c) && "aerial".equals(tvosWallMode(c))
                && android.os.Build.VERSION.SDK_INT >= 24 && !Perf.light(c) && !on(c, BLACK);
    }

    static String pinnedWall(Context c) {
        String pin = of(c).getString(WALL_PINNED, "");
        // Aura's own picture was the northern lights until the lake: whoever kept it on keeps Aura's own
        return "aurora.webp".equals(pin) ? "lake.webp" : pin;
    }

    static void setPinnedWall(Context c, String key) {
        if (key == null || key.isEmpty()) of(c).edit().remove(WALL_PINNED).apply();
        else of(c).edit().putString(WALL_PINNED, key).apply();
    }

    /**
     * The home screen's style: "aura" (the sidebar, widgets, then apps) or "tvos" (apps alone on a
     * frosted dock low on the screen, the photograph above, as on Apple TV). With the tvOS style the
     * sidebar is hidden unless {@link #DOCK_SIDEBAR} brings it back, sliding in from the left.
     */
    static final String LAYOUT = "set_layout", DOCK_SIDEBAR = "set_dock_sidebar", DOCK_WIDGETS = "set_dock_widgets";
    static final String HOME_APPEARANCE = "set_home_appearance";

    /** Light frosts Home's glass; dark smoke, as before it came, is the default. */
    static boolean lightHomeGlass(Context c) {
        return of(c).getBoolean(HOME_APPEARANCE, false);
    }

    static boolean tvos(Context c) {
        return "tvos".equals(layout(of(c)));
    }

    private static String layout(SharedPreferences sp) {
        return "tvos".equals(sp.getString(LAYOUT, "aura")) ? "tvos" : "aura";
    }

    static synchronized void switchLayout(Context c) {
        SharedPreferences sp = of(c);
        String current = layout(sp);
        changeLayout(sp, current, "tvos".equals(current) ? "aura" : "tvos");
    }

    static synchronized void setLayout(Context c, String next) {
        SharedPreferences sp = of(c);
        String current = layout(sp);
        if (!current.equals(next)) changeLayout(sp, current, next);
    }

    private static void changeLayout(SharedPreferences sp, String current, String next) {
        // Keep the active keys for existing readers and old backups. On the first switch, their
        // effective values (including legacy flags) become the outgoing layout's saved appearance.
        String nextNames = sp.getString(NAME_MODE + "_" + next, defaultNameMode(next));
        sp.edit()
                .putString(TILE_STYLE + "_" + current, tileStyle(sp))
                .putString(NAME_MODE + "_" + current, nameMode(sp))
                .putString(TILE_STYLE, sp.getString(TILE_STYLE + "_" + next, defaultTileStyle(sp, next)))
                .putString(NAME_MODE, nextNames)
                .putBoolean(NAMES_ALWAYS, "always".equals(nextNames))
                .putString(LAYOUT, next)
                .apply();
    }

    static boolean dockSidebar(Context c) {
        return of(c).getBoolean(DOCK_SIDEBAR, false);
    }

    static boolean dockWidgets(Context c) {
        return of(c).getBoolean(DOCK_WIDGETS, false);
    }

    static final String NAME_MODE = "set_name_mode";
    static final String[] NAME_MODES = {"tvos", "focus", "always", "hidden"};
    static final int[] NAME_LABELS = {R.string.names_tvos, R.string.names_focus, R.string.names_always, R.string.hidden};

    static String nameMode(Context c) {
        return nameMode(of(c));
    }

    private static String nameMode(SharedPreferences sp) {
        String m = sp.getString(NAME_MODE, null);
        if (m != null && java.util.Arrays.asList(NAME_MODES).contains(m)) return m;
        if (on(sp, NAMES_ALWAYS)) return "always";
        return defaultNameMode(layout(sp));
    }

    private static String defaultNameMode(String layout) {
        return "tvos".equals(layout) ? "tvos" : "focus";
    }

    static final String WIDGET_ORDER = "set_widget_order", WIDGETS_HIDDEN = "set_widgets_hidden";
    static final String DEFAULT_WIDGET_ORDER = "1,3,2,0";

    /** The widgets' order, as indexes into {@link HomeActivity#WIDGET_IDS} (sky, stack, today, hub). */
    static List<Integer> widgetOrder(Context c) {
        int n = HomeActivity.WIDGET_IDS.length;
        List<Integer> out = new ArrayList<>();
        for (String s : of(c).getString(WIDGET_ORDER, DEFAULT_WIDGET_ORDER).split(",")) {
            try {
                int i = Integer.parseInt(s.trim());
                if (i >= 0 && i < n && !out.contains(i)) out.add(i);
            } catch (NumberFormatException ignored) {
            }
        }
        for (int i : new int[]{1, 3, 2, 0}) if (i < n && !out.contains(i)) out.add(i);
        return out;
    }

    static void setWidgetOrder(Context c, List<Integer> order) {
        StringBuilder b = new StringBuilder();
        for (int i : order) b.append(b.length() > 0 ? "," : "").append(i);
        of(c).edit().putString(WIDGET_ORDER, b.toString()).apply();
    }

    /** Calm 2-card Aura default: Smart Stack + Quick Hub visible; Sky (weather) and Today opt-in. */
    static Set<String> defaultHiddenWidgets() {
        Set<String> s = new HashSet<>();
        s.add("sky");
        s.add("today");
        return s;
    }

    /**
     * Once, on the first start of 8.0: a TV that already had Aura keeps its widget row as it was
     * (Weather, Smart Stack, Today, in its order), with Quick Hub added switched off. Only a new
     * install gets the 2-card default.
     */
    static void keepWidgetsOnUpgrade(Context c) {
        SharedPreferences dev = device(c);
        if (dev.getBoolean("widgets_80", false)) return;
        if (dev.getBoolean("welcomed", false)) {
            for (Profiles.Profile p : Profiles.all(c)) {
                SharedPreferences sp = of(c, p.id);
                Set<String> hidden = new HashSet<>(sp.getStringSet(WIDGETS_HIDDEN, new HashSet<>()));
                hidden.add("hub");
                SharedPreferences.Editor ed = sp.edit().putStringSet(WIDGETS_HIDDEN, hidden);
                if (!sp.contains(WIDGET_ORDER)) ed.putString(WIDGET_ORDER, "0,1,2,3");
                ed.apply();
            }
        }
        dev.edit().putBoolean("widgets_80", true).apply();
    }

    static Set<String> hiddenWidgets(Context c) {
        SharedPreferences sp = of(c);
        if (!sp.contains(WIDGETS_HIDDEN)) return defaultHiddenWidgets();
        return new HashSet<>(sp.getStringSet(WIDGETS_HIDDEN, new HashSet<>()));
    }

    static void hideWidget(Context c, String id, boolean hide) {
        Set<String> s = hiddenWidgets(c);
        if (hide) s.add(id);
        else s.remove(id);
        of(c).edit().putStringSet(WIDGETS_HIDDEN, s).apply();
    }

    static Set<String> hidden(Context c) {
        return new HashSet<>(of(c).getStringSet(HIDDEN, new HashSet<>()));
    }

    static void hide(Context c, String pkg, boolean hide) {
        Set<String> s = hidden(c);
        if (hide) s.add(pkg);
        else s.remove(pkg);
        of(c).edit().putStringSet(HIDDEN, s).apply();
    }
}

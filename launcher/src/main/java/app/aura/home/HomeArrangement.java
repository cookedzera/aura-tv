package app.aura.home;

import android.content.SharedPreferences;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.List;

/** Profile layout metadata. Widget tags never enter the package/folder order. */
final class HomeArrangement {
    /** Header widgets that can also move onto the Bento grid (indices 0..3). */
    static final String[] TAG = {"widget:sky", "widget:stack", "widget:today", "widget:hub"};
    static final String[] POSITION = {Prefs.SKY_AT, "home_stack_position_v1", "home_today_position_v1", "home_hub_position_v1"};

    /** Dedicated daily Bento widgets placed directly on the Home canvas (indices 4..7). */
    static final int HEADER_COUNT = TAG.length;
    static final String[] DAILY_TAG = {"widget:apps", "widget:date", "widget:audio", "widget:news"};
    static final String[] DAILY_POS = {"home_apps_position_v1", "home_date_position_v1", "home_audio_position_v1", "home_news_position_v1"};
    static final int[] DAILY_NAMES = {R.string.widget_apps, R.string.widget_date, R.string.widget_audio, R.string.widget_news};
    static final int[] DAILY_DEFAULT_SPAN = {HomeGrid.SMALL, HomeGrid.SMALL, HomeGrid.WIDE, HomeGrid.WIDE};
    static final int DAILY_APPS = HEADER_COUNT, DAILY_DATE = HEADER_COUNT + 1, DAILY_AUDIO = HEADER_COUNT + 2,
            DAILY_NEWS = HEADER_COUNT + 3;
    static final int TOTAL_WIDGETS = HEADER_COUNT + DAILY_TAG.length;

    static int widget(String tag) {
        if (tag == null) return -1;
        for (int i = 0; i < TAG.length; i++) if (TAG[i].equals(tag)) return i;
        for (int i = 0; i < DAILY_TAG.length; i++) if (DAILY_TAG[i].equals(tag)) return HEADER_COUNT + i;
        return -1;
    }

    static boolean isDaily(int id) {
        return id >= HEADER_COUNT && id < TOTAL_WIDGETS;
    }

    static String tagOf(int id) {
        return isDaily(id) ? DAILY_TAG[id - HEADER_COUNT] : TAG[id];
    }

    static String posKeyOf(int id) {
        return isDaily(id) ? DAILY_POS[id - HEADER_COUNT] : POSITION[id];
    }

    static int defaultSpan(int id) {
        return isDaily(id) ? DAILY_DEFAULT_SPAN[id - HEADER_COUNT] : HomeGrid.WIDE;
    }

    static boolean allowsSmall(int id) {
        return isDaily(id);
    }

    static boolean allowsLarge(int id) {
        return !isDaily(id) || id == DAILY_AUDIO || id == DAILY_NEWS;
    }

    static int spanOf(SharedPreferences p, int id) {
        int def = defaultSpan(id);
        int span = Prefs.tileSpan(p, tagOf(id), def);
        if (span == HomeGrid.SMALL && !allowsSmall(id)) return HomeGrid.WIDE;
        if (span == HomeGrid.LARGE && !allowsLarge(id)) return HomeGrid.WIDE;
        return span;
    }

    static int position(SharedPreferences p, int id) {
        try { return Math.max(0, p.getInt(posKeyOf(id), 0)); }
        catch (ClassCastException invalidBackup) { return 0; }
    }

    /**
     * Where the widget sits in a category tab: its own place there once something was moved in that tab,
     * else the same place as on All apps, so switching tabs never rearranges Home.
     */
    static int position(SharedPreferences p, int id, String tab) {
        if (isDaily(id) || tab == null || !p.contains(inTab(id, tab))) return position(p, id);
        try { return Math.max(0, p.getInt(inTab(id, tab), 0)); }
        catch (ClassCastException invalidBackup) { return position(p, id); }
    }

    private static String inTab(int id, String tab) {
        return posKeyOf(id) + ":" + tab;
    }

    static boolean anyHeader(SharedPreferences p) {
        for (String key : POSITION) if (p.contains(key)) return true;
        return false;
    }

    static boolean any(SharedPreferences p) {
        if (anyHeader(p)) return true;
        for (String key : DAILY_POS) if (p.contains(key)) return true;
        return false;
    }

    /** An undo point for the widgets' places and {@code also}, whatever else the action writes. */
    static Undo undo(SharedPreferences p, String focus, String... also) {
        String[] keys = new String[POSITION.length + DAILY_POS.length + also.length];
        System.arraycopy(POSITION, 0, keys, 0, POSITION.length);
        System.arraycopy(DAILY_POS, 0, keys, POSITION.length, DAILY_POS.length);
        System.arraycopy(also, 0, keys, POSITION.length + DAILY_POS.length, also.length);
        return new Undo(p, focus, keys);
    }

    /** In the order they stand on {@code tab} (null: All apps). */
    static List<Integer> visible(SharedPreferences p, java.util.Set<String> hidden, String tab) {
        return visible(p, hidden, tab, false);
    }

    /**
     * Widgets to show on {@code tab} (null: Home / All apps). Daily Bento widgets stay strictly on
     * Home so they never crowd category tabs; with {@code cleanTab}, category tabs stay apps-only.
     */
    static List<Integer> visible(SharedPreferences p, java.util.Set<String> hidden, String tab, boolean cleanTab) {
        List<Integer> out = new ArrayList<>(TOTAL_WIDGETS);
        if (tab != null && cleanTab) return out;
        for (int id = 0; id < TAG.length; id++) {
            if (!p.contains(POSITION[id]) || hidden.contains(HomeActivity.WIDGET_IDS[id])) continue;
            insertOrdered(out, p, id, tab);
        }
        if (tab == null) {
            for (int d = 0; d < DAILY_TAG.length; d++) {
                int id = HEADER_COUNT + d;
                if (!p.contains(DAILY_POS[d])) continue;
                insertOrdered(out, p, id, null);
            }
        }
        return out;
    }

    private static void insertOrdered(List<Integer> out, SharedPreferences p, int id, String tab) {
        int at = 0;
        while (at < out.size() && position(p, out.get(at), tab) <= position(p, id, tab)) at++;
        out.add(at, id);
    }

    static void save(SharedPreferences p, List<String> apps, List<Cell> cells, int fixed) {
        save(p.edit().putString("dock", TextUtils.join(",", apps)), cells, fixed, null);
    }

    /** The widgets' places in one category tab; its apps' order is the category's own. */
    static void saveTab(SharedPreferences p, List<Cell> cells, int fixed, String tab) {
        save(p.edit(), cells, fixed, tab);
    }

    private static void save(SharedPreferences.Editor edit, List<Cell> cells, int fixed, String tab) {
        for (int i = fixed; i < cells.size(); i++) {
            int id = widget(cells.get(i).tag);
            if (id < 0) continue;
            if (tab != null && isDaily(id)) continue;
            edit.putInt(tab == null ? posKeyOf(id) : inTab(id, tab), i - fixed);
        }
        edit.apply();
    }

    // Single-level undo. Only restore keys owned by the action, and only if
    // another editor (folder, settings, backup import) hasn't touched them.
    static final class Undo {
        final SharedPreferences owner;
        final String focus;
        final String[] keys;
        final Object[] before;
        Object[] after;

        Undo(SharedPreferences p, String focus, String... keys) {
            this.owner = p;
            this.focus = focus;
            this.keys = keys;
            before = read();
        }

        private Object[] read() {
            Object[] state = new Object[keys.length];
            for (int i = 0; i < keys.length; i++) {
                String k = keys[i];
                if (!owner.contains(k)) continue;
                try {
                    if ("dock".equals(k)) state[i] = owner.getString(k, null);
                    else if (Prefs.GRID_PAGES.equals(k)) state[i] = owner.getBoolean(k, true);
                    else if (Prefs.WIDGETS_HIDDEN.equals(k)) state[i] = new java.util.HashSet<>(owner.getStringSet(k, new java.util.HashSet<>()));
                    else state[i] = owner.getInt(k, 0);
                } catch (ClassCastException invalidBackup) { state[i] = null; }
            }
            return state;
        }

        boolean changed() {
            after = read();
            return !java.util.Arrays.equals(before, after);
        }

        boolean valid(SharedPreferences p) {
            return p == owner && after != null && java.util.Arrays.equals(after, read());
        }

        void restore() {
            SharedPreferences.Editor edit = owner.edit();
            for (int i = 0; i < keys.length; i++) {
                Object v = before[i];
                if (v instanceof String) edit.putString(keys[i], (String) v);
                else if (v instanceof Boolean) edit.putBoolean(keys[i], (Boolean) v);
                else if (v instanceof Integer) edit.putInt(keys[i], (Integer) v);
                else if (v instanceof java.util.Set) {
                    java.util.Set<String> names = new java.util.HashSet<>();
                    for (Object o : (java.util.Set<?>) v) names.add((String) o);
                    edit.putStringSet(keys[i], names);
                } else edit.remove(keys[i]);
            }
            edit.apply();
        }
    }
}

package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Library metadata. Artwork is read separately, for visible shows only. */
final class Shows {
    static final int NEXT = 0, NEW = 1, SAVED = 2, TOGETHER = 3, HIDDEN = 4;
    static final String SAVE = "shows_saved",
            SHARE = "shows_household",
            HIDE = "shows_hidden",
            FINISH = "shows_finished";

    static final class Entry {
        final String title, pkg, key;
        String subtitle = "", verb, episode, posterUri, localArt;
        float progress;
        long leftMin;
        Continue.Item source;
        Intent open;
        Picks.Pick legacy;

        Entry(String title, String pkg) {
            this.title = title;
            this.pkg = pkg == null ? "" : pkg;
            key = Shows.key(pkg, title);
        }
    }

    final List<List<Entry>> sections = new ArrayList<>();
    final LinkedHashMap<String, Entry> saved, together, hidden, finished;

    private static SharedPreferences store(Context c, String key) {
        return SHARE.equals(key) ? Prefs.device(c) : Prefs.of(c);
    }

    private static LinkedHashMap<String, Entry> load(Context c, String key) {
        LinkedHashMap<String, Entry> out = new LinkedHashMap<>();
        try {
            JSONArray a = new JSONArray(store(c, key).getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONArray row = a.optJSONArray(i);
                if (row == null || row.optString(0).trim().isEmpty()) continue;
                Entry e = new Entry(row.optString(0), row.optString(1));
                out.put(e.key, e);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    static String key(String pkg, String title) {
        return (pkg == null ? "" : pkg) + "/" + Continue.key(title);
    }

    /** What this viewer hid or finished here: the home card leaves it out as well. */
    static Set<String> gone(Context c) {
        Set<String> out = new HashSet<>(load(c, HIDE).keySet());
        out.addAll(load(c, FINISH).keySet());
        return out;
    }

    static synchronized void change(Context c, String key, Entry e, boolean add) {
        if (Profiles.kids(c)) return;
        LinkedHashMap<String, Entry> rows = load(c, key);
        if (add) rows.put(e.key, e);
        else rows.remove(e.key);
        JSONArray a = new JSONArray();
        for (Entry item : rows.values()) a.put(new JSONArray().put(item.title).put(item.pkg));
        store(c, key).edit().putString(key, a.toString()).apply();
    }

    static void save(Context c, String title, String pkg) {
        change(c, SAVE, new Entry(title, pkg), true);
    }

    private static String app(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return c.getString(R.string.shows_app);
        }
    }

    /**
     * Resolve only the selected row. Publish both the verb and intent together on the UI thread.
     */
    static Entry destination(Context c, Entry item) {
        String pkg = item.pkg;
        if (pkg.isEmpty() && item.legacy != null) {
            Watch.App provider = Watch.where(c, item.legacy);
            if (provider != null
                    && !provider.pkg.isEmpty()
                    && !Prefs.hidden(c).contains(provider.pkg)
                    && HomeKeys.allowed(c, provider.pkg)) pkg = provider.pkg;
        }
        Entry result = new Entry(item.title, pkg);
        action(c, result, item.source);
        return result;
    }

    private static void action(Context c, Entry e, Continue.Item source) {
        if (!e.pkg.isEmpty()) {
            String label = app(c, e.pkg);
            Intent i = source == null ? null : source.intent;
            if (i != null && !source.appOnly && isDeepLinkFor(c, i, e.pkg)) {
                Intent scoped = new Intent(i).setPackage(e.pkg);
                scoped.setSelector(null);
                scoped.setClipData(null);
                scoped.setFlags((scoped.getFlags()
                        & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                if (Compat.resolvesAllowed(c, scoped)) {
                    e.verb = c.getString(R.string.shows_link, label);
                    e.open = scoped;
                    return;
                }
            }
            PackageManager pm = c.getPackageManager();
            Intent launch = pm.getLeanbackLaunchIntentForPackage(e.pkg);
            if (launch == null) launch = pm.getLaunchIntentForPackage(e.pkg);
            if (launch != null) {
                e.verb = c.getString(R.string.shows_open_app, label);
                e.open = launch;
                return;
            }
        }
        Intent search =
                new Intent("android.search.action.GLOBAL_SEARCH")
                        .putExtra(android.app.SearchManager.QUERY, e.title);
        if (Compat.resolvesAllowed(c, search)) {
            e.open = search;
            e.verb = c.getString(R.string.shows_search);
        } else e.verb = c.getString(R.string.shows_no_app);
    }

    /**
     * Accepts real Android TV deep links beyond plain ACTION_VIEW+data: e.g. Jellyfin's explicit
     * StartupActivity+ItemId extra (action=null, data=null), Kodi's ACTION_GET_CONTENT+.Splash,
     * and JioHotstar's custom WATCH action, while rejecting root ACTION_MAIN and unsafe intents.
     */
    private static boolean isDeepLinkFor(Context c, Intent i, String pkg) {
        if (i.getSelector() != null || i.getClipData() != null || AppRepo.targetsPicker(i)) return false;
        if (pkg.equals(c.getPackageName())) return false;
        if (i.getComponent() != null && !pkg.equals(i.getComponent().getPackageName())) return false;
        String action = i.getAction();
        if (Intent.ACTION_MAIN.equals(action)) return false;
        if (Intent.ACTION_VIEW.equals(action) && i.getData() != null) return true;
        // a bare component with nothing to say which title is only the app's front door
        return (i.getComponent() != null || action != null)
                && (i.getData() != null || i.getExtras() != null && !i.getExtras().isEmpty());
    }

    private boolean blocked(Entry e) {
        return hidden.containsKey(e.key) || finished.containsKey(e.key);
    }

    private void add(Context c, int page, Entry e, Continue.Item source, Set<String> excluded) {
        if (!e.pkg.isEmpty() && (excluded.contains(e.pkg) || !HomeKeys.allowed(c, e.pkg))) return;
        if (page != HIDDEN && blocked(e)) return;
        e.source = source;
        sections.get(page).add(e);
    }

    /**
     * Run only on demand, off the UI thread. The listing belongs to the TV, not a streaming
     * profile.
     */
    Shows(Context c) {
        for (int i = 0; i <= HIDDEN; i++) sections.add(new ArrayList<>());
        saved = load(c, SAVE);
        together = load(c, SHARE);
        hidden = load(c, HIDE);
        finished = load(c, FINISH);
        if (Profiles.kids(c)) return;
        Set<String> excluded = Prefs.hidden(c);
        List<Continue.Item> list = Continue.listings(c, 32);
        for (Continue.Item it : Watched.recent(c, null, 12, null, false)) if (!Watched.alreadyListed(it, list)) list.add(it);
        Set<String> seen = new HashSet<>();
        for (Continue.Item it : list) {
            Entry e = new Entry(it.title, it.pkg);
            if (!seen.add(e.key)) continue;
            e.subtitle = it.sub;
            e.progress = it.progress;
            e.leftMin = it.leftMin;
            e.episode = it.episode;
            e.posterUri = it.posterUri;
            e.localArt = it.localArt;
            add(c, NEXT, e, it, excluded);
        }
        Map<String, String> previous = new LinkedHashMap<>();
        for (Map<String, Entry> choices : java.util.Arrays.asList(saved, finished, hidden))
            for (Entry prior : choices.values()) previous.put(Continue.key(prior.title), prior.pkg);
        for (Picks.Pick pick : Watch.mine(c)) {
            // A Watch-list entry only knows its title. Preserve a user-recorded
            // package when one exists, without a provider network call per row.
            Entry e = new Entry(pick.name, previous.get(Continue.key(pick.name)));
            e.legacy = pick;
            e.localArt = pick.poster;
            e.subtitle = pick.line;
            saved.put(e.key, e);
        }
        // Reuse the exact title's artwork, never copy playback position to another profile.
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (Entry e : sections.get(NEXT)) byKey.put(e.key, e);
        for (Entry e : saved.values()) {
            Entry active = byKey.get(e.key);
            if (active != null) {
                e.posterUri = active.posterUri;
                if (e.localArt == null) e.localArt = active.localArt;
                e.progress = active.progress;
                e.subtitle = active.subtitle;
                e.episode = active.episode;
            }
            add(c, SAVED, e, active == null ? null : active.source, excluded);
        }
        for (Entry e : together.values()) {
            Entry known = byKey.get(e.key);
            if (known == null) known = saved.get(e.key);
            if (known != null) {
                e.posterUri = known.posterUri;
                e.localArt = known.localArt;
            }
            add(c, TOGETHER, e, null, excluded);
        }
        for (Entry e : hidden.values()) add(c, HIDDEN, e, null, excluded);
        for (Entry e : finished.values()) add(c, HIDDEN, e, null, excluded);
        List<Entry> tracked = new ArrayList<>(sections.get(NEXT));
        tracked.addAll(sections.get(SAVED));
        tracked.addAll(sections.get(TOGETHER));
        for (Fresh.Show release : Fresh.load(c)) {
            for (Entry e : tracked) {
                if (!e.pkg.isEmpty() && !e.pkg.equals(release.pkg)) continue;
                if (!Continue.sameSeries(Continue.key(e.title), Continue.key(release.name)))
                    continue;
                Entry episode = new Entry(release.name, release.pkg);
                episode.subtitle = release.episode;
                episode.localArt = release.art;
                add(c, NEW, episode, null, excluded);
                break;
            }
        }
    }
}

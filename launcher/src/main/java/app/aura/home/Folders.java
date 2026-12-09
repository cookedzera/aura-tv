package app.aura.home;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * App folders, as on Apple TV: a few apps gathered into one tile. Kept in Aura's settings as
 * {id: {name, apps: [package…]}}; the grid holds a folder by its tag "folder:id".
 */
final class Folders {
    static final class Folder {
        final String id;
        String name;
        final List<String> apps = new ArrayList<>();

        Folder(String id, String name) {
            this.id = id;
            this.name = name;
        }

        String tag() {
            return "folder:" + id;
        }
    }

    /** Names offered for a folder, so naming one needs no keyboard; any other can be typed. */
    private static final int[] NAMES = {R.string.folder_movies, R.string.genre_music, R.string.folder_kids, R.string.folder_sports,
            R.string.folder_news, R.string.folder_games, R.string.folder_tools, R.string.folder_favourites};

    /** {@link #NAMES} in the TV's language. */
    private static String[] names(Context c) {
        String[] out = new String[NAMES.length];
        for (int i = 0; i < NAMES.length; i++) out[i] = c.getString(NAMES[i]);
        return out;
    }
    private static final String KEY = "folders";

    private Folders() { }

    static synchronized Map<String, Folder> all(Context c) {
        Map<String, Folder> out = new LinkedHashMap<>();
        try {
            JSONObject o = new JSONObject(Prefs.of(c).getString(KEY, "{}"));
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String id = it.next();
                JSONObject f = o.getJSONObject(id);
                Folder folder = new Folder(id, f.optString("name", c.getString(R.string.folder)));
                JSONArray apps = f.optJSONArray("apps");
                for (int i = 0; apps != null && i < apps.length(); i++) folder.apps.add(apps.getString(i));
                out.put(id, folder);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static void save(Context c, Map<String, Folder> all) {
        JSONObject o = new JSONObject();
        try {
            for (Folder f : all.values()) {
                if (f.apps.isEmpty()) continue; // an empty folder simply goes away
                o.put(f.id, new JSONObject().put("name", f.name).put("apps", new JSONArray(f.apps)));
            }
        } catch (JSONException ignored) {
        }
        Prefs.of(c).edit().putString(KEY, o.toString()).apply();
    }

    /** The folder holding {@code pkg}, or null. */
    static synchronized Folder of(Context c, String pkg) {
        for (Folder f : all(c).values()) if (f.apps.contains(pkg)) return f;
        return null;
    }

    /** A new folder with the first unused name, holding {@code pkg}; returns it. */
    static synchronized Folder create(Context c, String pkg) {
        Map<String, Folder> all = all(c);
        Folder f = new Folder(nextId(all), firstUnusedName(c, all));
        removeEverywhere(all, pkg);
        f.apps.add(pkg);
        all.put(f.id, f);
        save(c, all);
        return f;
    }

    /** Creates a new folder with {@code name} (or first unused preset name) holding all non-empty {@code pkgs}. */
    static synchronized Folder createWith(Context c, String name, List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return null;
        List<String> clean = new ArrayList<>();
        for (String raw : pkgs) {
            if (raw == null) continue;
            String pkg = raw.trim();
            if (!pkg.isEmpty() && !clean.contains(pkg)) clean.add(pkg);
        }
        if (clean.isEmpty()) return null;
        Map<String, Folder> all = all(c);
        String trimmed = name != null ? name.trim() : "";
        String folderName = trimmed.isEmpty() ? firstUnusedName(c, all) : trimmed;
        Folder f = new Folder(nextId(all), folderName);
        for (String pkg : clean) {
            removeEverywhere(all, pkg);
            f.apps.add(pkg);
        }
        all.put(f.id, f);
        save(c, all);
        return f;
    }

    static synchronized void add(Context c, String id, String pkg) {
        Map<String, Folder> all = all(c);
        Folder f = all.get(id);
        if (f == null) return;
        removeEverywhere(all, pkg);
        f.apps.add(pkg);
        save(c, all);
    }

    /** Adds every non-empty package in {@code pkgs} to existing folder {@code id}, saving once. */
    static synchronized void addAll(Context c, String id, List<String> pkgs) {
        if (id == null || pkgs == null || pkgs.isEmpty()) return;
        Map<String, Folder> all = all(c);
        Folder f = all.get(id);
        if (f == null) return;
        boolean changed = false;
        for (String raw : pkgs) {
            if (raw == null) continue;
            String pkg = raw.trim();
            if (pkg.isEmpty()) continue;
            removeEverywhere(all, pkg);
            f.apps.add(pkg);
            changed = true;
        }
        if (changed) save(c, all);
    }

    /** Replaces all folders for the current profile atomically, dropping empty ones and deduplicating apps across folders. */
    static synchronized void replaceAll(Context c, Map<String, Folder> replacement) {
        Map<String, Folder> clean = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        if (replacement != null) {
            String fallbackName = c.getString(R.string.folder);
            for (Map.Entry<String, Folder> e : replacement.entrySet()) {
                Folder src = e.getValue();
                if (src == null) continue;
                String id = src.id != null && !src.id.trim().isEmpty() ? src.id.trim()
                        : (e.getKey() != null ? e.getKey().trim() : "");
                if (id.isEmpty() || clean.containsKey(id)) continue;
                String folderName = src.name != null && !src.name.trim().isEmpty() ? src.name.trim() : fallbackName;
                Folder dst = new Folder(id, folderName);
                for (String raw : src.apps) {
                    if (raw == null) continue;
                    String pkg = raw.trim();
                    if (!pkg.isEmpty() && seen.add(pkg)) dst.apps.add(pkg);
                }
                if (!dst.apps.isEmpty()) clean.put(id, dst);
            }
        }
        save(c, clean);
    }

    /** All non-empty folders as {@code [{"id":..., "name":..., "apps":[...]}, ...]}. */
    static synchronized JSONArray toJsonArray(Context c) {
        JSONArray out = new JSONArray();
        try {
            for (Folder f : all(c).values()) {
                if (f.apps.isEmpty()) continue;
                out.put(new JSONObject()
                        .put("id", f.id)
                        .put("name", f.name)
                        .put("apps", new JSONArray(f.apps)));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static String firstUnusedName(Context c, Map<String, Folder> all) {
        String[] names = names(c);
        for (String n : names) {
            boolean used = false;
            for (Folder f : all.values()) if (f.name.equalsIgnoreCase(n)) used = true;
            if (!used) return n;
        }
        return names[0];
    }

    private static String nextId(Map<String, Folder> all) {
        long t = System.currentTimeMillis();
        String id = Long.toString(t, 36);
        while (all.containsKey(id)) id = Long.toString(++t, 36);
        return id;
    }

    static synchronized void remove(Context c, String pkg) {
        Map<String, Folder> all = all(c);
        removeEverywhere(all, pkg);
        save(c, all);
    }

    /** Any name you like (typed with the keyboard, or one of the suggestions). */
    static synchronized void rename(Context c, String id, String name) {
        Map<String, Folder> all = all(c);
        Folder f = all.get(id);
        if (f == null || name == null || name.trim().isEmpty()) return;
        f.name = name.trim();
        save(c, all);
    }

    /** The preset names no folder uses yet, to offer as one-press names. */
    static synchronized List<String> suggestions(Context c) {
        List<String> out = new ArrayList<>();
        Map<String, Folder> all = all(c);
        for (String n : names(c)) {
            boolean used = false;
            for (Folder f : all.values()) if (f.name.equalsIgnoreCase(n)) used = true;
            if (!used) out.add(n);
        }
        return out;
    }

    /** Every app back on the grid. */
    static synchronized void dissolve(Context c, String id) {
        Map<String, Folder> all = all(c);
        all.remove(id);
        save(c, all);
    }

    private static void removeEverywhere(Map<String, Folder> all, String pkg) {
        for (Folder f : all.values()) f.apps.remove(pkg);
    }
}

package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Your setup in one small file, saved to your phone and brought back after a reinstall or onto
 * another TV: profiles, app order, folders, hidden apps, tiles, widgets, remote buttons, the
 * screensaver's scene, Tonight's pick, the weather's city and the parents' PIN (as its hash, so a
 * kids' profile arrives locked). Android's own backup isn't used (it
 * would carry this TV's debugging key too), and photos stay on the phone they came from.
 *
 * Kept as {"aura": 1, "files": {name: {key: [type, value]}}}, each setting with its type.
 */
final class Backup {
    private static final int VERSION = 1;
    /** This TV's own state, never carried to another: its debugging link, crash history, caches and sign-ins. */
    private static final Set<String> LOCAL = new HashSet<>(Arrays.asList(
            "adb_ok", "adb_open", "keys_lag", "keys_healing", "keys_list", "logs_revoked", "crashes", "saver_crashes",
            "safe_at", "setup_note", "welcome_resume", "welcome_resume_perms", "welcome_pc", "news_seen",
            "update_ver", "update_seen", "update_told", "listings_asked", "tmdb_session", "tmdb_account", "tmdb_user", "tmdb_alt",
            "pick_made_for", "pick_count", "pick_at", "geo_at", "geo_way", "wx_at", "wx", "saver_prev", "saver_turn",
            "sleepAt", "sleepVol", "sleepSet", "sleepEnd",
            "known_pkgs", "new_pkgs", "welcomed", "keys_wanted", "adb_paired", "adb_tls_port", "set_light",
            "game_mode", "gm_prev_perf", "gm_prev_parallax", "gm_prev_flyovers", "gm_prev_scenes", "gm_profile",
            "bedtime_prev_profile", "bedtime_switched_to", "shield_prev_mode", "shield_prev_host",
            "wall", "daily_seen", "wall_deck", "wall_known", "wall_recent",
            "focus_key", "focus_at", "focus_time", "speed_asked", "warm_at", "warm_n", "warm_self",
            "watched", "wx_json", "wx_temp", "wx_code", "wx_day", "wx_f", Safety.TIDIED, Safety.FREED, "widgets_80",
            "media_pkg", "media_engine", "media_title", "media_by", "media_uri", "media_prog", "media_at",
            "home_choice_ignored", HomeRole.CONFIRMED, HomeRole.TEST_BOOT, HomeRole.BOOTS, HomeRole.SURVIVED,
            HomeKeys.NATIVE_VOLUME, "home_takeover", "retired_home", "debloated", "orig_home",
            "companion_peers", "companion_code", "companion_code_at", "companion_code_shown", "companion_night_vol",
            "dlna_uuid", "trouble_starts", "trouble_exit_seen", "trouble_bg_kills",
            "gallery_nasa", "gallery_market", "gallery_rr", "photos_keep", "saver_safe_msg"));

    private Backup() { }

    /** Every settings file Aura keeps: the shared one (also the first profile's), the profile list, each other profile. */
    private static List<String> files(Context c) {
        List<String> out = new java.util.ArrayList<>(Arrays.asList("aura", "aura_profiles"));
        for (Profiles.Profile p : Profiles.all(c)) if (!Profiles.MAIN.equals(p.id)) out.add("aura_" + p.id);
        return out;
    }

    static String export(Context c) {
        return export(c, true);
    }

    static String export(Context c, boolean pin) {
        JSONObject files = new JSONObject();
        try {
            for (String name : files(c)) {
                JSONObject o = new JSONObject();
                for (Map.Entry<String, ?> e : c.getSharedPreferences(name, Context.MODE_PRIVATE).getAll().entrySet()) {
                    if (LOCAL.contains(e.getKey()) || !pin && e.getKey().equals(Profiles.PIN)) continue;
                    Object v = e.getValue();
                    String t = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l"
                            : v instanceof Float ? "f" : v instanceof Set ? "S" : "s";
                    o.put(e.getKey(), new JSONArray().put(t).put(v instanceof Set ? new JSONArray((Set<?>) v) : v));
                }
                files.put(name, o);
            }
            return new JSONObject().put("aura", VERSION).put("made", System.currentTimeMillis()).put("files", files).toString(1);
        } catch (JSONException e) {
            return "{}";
        }
    }

    /**
     * Brings a saved setup back; the number of settings restored. Profiles are replaced whole; the
     * shared file keeps this TV's own state and takes everything else from the copy.
     */
    static int restore(Context c, String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        if (root.optInt("aura", 0) < 1) throw new JSONException("not an Aura backup");
        JSONObject files = root.getJSONObject("files");
        // every entry read first: a file broken halfway must not leave a profile already emptied
        for (Iterator<String> it = files.keys(); it.hasNext(); ) {
            JSONObject o = files.getJSONObject(it.next());
            for (Iterator<String> ks = o.keys(); ks.hasNext(); ) {
                JSONArray tv = o.getJSONArray(ks.next());
                if (tv.length() != 2) throw new JSONException("not a setting");
                // the very reads the second pass makes, so a wrong-typed value fails here, before any change
                switch (tv.getString(0)) {
                    case "b": tv.getBoolean(1); break;
                    case "i": tv.getInt(1); break;
                    case "l": tv.getLong(1); break;
                    case "f": tv.getDouble(1); break;
                    case "S":
                        JSONArray a = tv.getJSONArray(1);
                        for (int i = 0; i < a.length(); i++) a.getString(i);
                        break;
                    default: tv.getString(1);
                }
            }
        }
        int n = 0;
        for (Iterator<String> it = files.keys(); it.hasNext(); ) {
            String name = it.next();
            if (!name.matches("aura(_[a-z0-9]+)?") || name.equals("aura_usage")) continue;
            JSONObject o = files.getJSONObject(name);
            SharedPreferences sp = c.getSharedPreferences(name, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            if (!name.equals("aura")) {
                ed.clear();
            } else {
                for (String existing : sp.getAll().keySet()) {
                    // the parents' PIN goes with the kids' profiles it guards, never taken away by a backup made without one
                    if (!LOCAL.contains(existing) && !Profiles.PIN.equals(existing)) ed.remove(existing);
                }
            }
            for (Iterator<String> ks = o.keys(); ks.hasNext(); ) {
                String k = ks.next();
                if (LOCAL.contains(k)) continue;
                JSONArray tv = o.getJSONArray(k);
                switch (tv.getString(0)) {
                    case "b":
                        ed.putBoolean(k, tv.getBoolean(1));
                        break;
                    case "i":
                        ed.putInt(k, tv.getInt(1));
                        break;
                    case "l":
                        ed.putLong(k, tv.getLong(1));
                        break;
                    case "f":
                        ed.putFloat(k, (float) tv.getDouble(1));
                        break;
                    case "S":
                        Set<String> set = new HashSet<>();
                        JSONArray a = tv.getJSONArray(1);
                        for (int i = 0; i < a.length(); i++) set.add(a.getString(i));
                        ed.putStringSet(k, set);
                        break;
                    default:
                        ed.putString(k, tv.getString(1));
                }
                n++;
            }
            ed.commit();
        }
        // the profile in use, remote buttons and shelf caches are read once and kept: read afresh
        Profiles.forget();
        HomeKeys.forgetKeys();
        Continue.clearCache();
        TopShelf.clearCache();
        return n;
    }
}

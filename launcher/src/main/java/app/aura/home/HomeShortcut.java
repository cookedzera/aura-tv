package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Build;

/** Stable profile-owned shortcut. Persist a package or exact TV input ID, never a launch intent. */
final class HomeShortcut {
    static final String KEY = "home_ok";
    private static final String LABEL = "home_ok_label";

    static String id(Context c) {
        return Profiles.kids(c) ? "" : Prefs.of(c).getString(KEY, "");
    }

    static String label(Context c) {
        return id(c).isEmpty() ? c.getString(R.string.home_ok_default)
                : Prefs.of(c).getString(LABEL, c.getString(R.string.watch_tv_now));
    }

    static void set(Context c, String id, String label) {
        if (Profiles.kids(c)) return;
        Prefs.of(c).edit().putString(KEY, id).putString(LABEL, label).apply();
    }

    static final class Target {
        Intent intent;
        boolean standby;
    }

    /** Called on the worker. Unknown power state must not be a veto. */
    static Target resolve(Context c, String id) {
        Target t = new Target();
        if (id.isEmpty() || !id.equals(id(c)) || !HomeKeys.allowed(c, id) || Prefs.hidden(c).contains(id)) return t;
        try {
            if ("shows:mine".equals(id)) {
                t.intent = new Intent(c, MyShows.class);
            } else if (id.startsWith("input:")) {
                if (Compat.noTvInputs(c)) return t;
                TvInputManager tv = Compat.svc(c, TvInputManager.class);
                if (tv == null) return t;
                for (TvInputInfo info : tv.getTvInputList()) {
                    if (!id.equals("input:" + info.getId())) continue;
                    if (Build.VERSION.SDK_INT >= 24 && info.isHidden(c)) return t;
                    if (!info.isPassthroughInput() && !ControlCenter.builtInTuner(info)) return t;
                    t.intent = ControlCenter.resolveInputIntent(c, info.getId());
                    if (info.isPassthroughInput()) t.standby = tv.getInputState(info.getId())
                            == TvInputManager.INPUT_STATE_CONNECTED_STANDBY;
                    break;
                }
            } else {
                t.intent = c.getPackageManager().getLeanbackLaunchIntentForPackage(id);
                if (t.intent == null) t.intent = c.getPackageManager().getLaunchIntentForPackage(id);
            }
        } catch (RuntimeException ignored) { }
        return t;
    }

    private HomeShortcut() { }
}

package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * What's new, for someone who has just updated, from whichever version: one page, once, in the scene
 * the welcome is set in ({@link Welcome}, page {@link #PAGE}). A fresh install never sees it: the
 * welcome is its introduction.
 */
final class WhatsNew {
    /** The news on show: raised when a release has news of its own. */
    static final int EDITION = 81;
    /** The last edition this TV was shown (or was installed with), kept with the TV's own settings. */
    static final String SEEN = "news_seen";
    /** Its page in the welcome. */
    static final int PAGE = 9;

    private WhatsNew() { }

    /**
     * Whether this TV has news it hasn't been shown: Aura was updated (not just installed) since the
     * last edition it saw. A TV that has just been installed with this edition is marked as having
     * seen it. Not in a kids' profile, which waits for the grown-ups' own.
     */
    static boolean due(Context c) {
        SharedPreferences p = Prefs.device(c);
        if (p.getInt(SEEN, 0) >= EDITION) return false;
        if (Updater.justInstalled(c)) {
            seen(c);
            return false;
        }
        return !Profiles.kids(c);
    }

    static void seen(Context c) {
        Prefs.device(c).edit().putInt(SEEN, EDITION).apply();
    }
}

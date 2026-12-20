package app.aura.home;

import android.accessibilityservice.AccessibilityService;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/**
 * The app's own "Skip intro", "Skip recap" or "Next episode" button, looked for only as quick controls
 * open over it or the remote's Skip button is pressed, and pressed as a finger would. Nothing else on
 * the screen is kept, and nothing is watched in between. Worker threads only: an app may be slow to answer.
 */
final class SkipButton {
    private static final int MAX = 400, UP = 3, LONGEST = 40;
    private static final long TIME_MS = 900;

    private static final String[] WORDS = {
            "skip intro", "skip recap", "skip opening", "skip credits", "skip song", "skip titles", "skip ad",
            "next episode", "play next", "watch next",
            "intro überspringen", "vorspann überspringen", "rückblick überspringen", "abspann überspringen", "nächste folge",
            "omitir intro", "saltar intro", "omitir resumen", "saltar resumen", "siguiente episodio",
            "ignorer l'intro", "passer l'intro", "passer le récap", "ignorer le récap", "épisode suivant",
            "salta intro", "salta l'intro", "salta sigla", "salta riassunto", "prossimo episodio", "episodio successivo",
            "pular abertura", "pular intro", "pular resumo", "próximo episódio",
            "introyu atla", "özeti atla", "sonraki bölüm",
            "इंट्रो छोड़ें", "इंट्रो स्किप", "रीकैप छोड़ें", "अगला एपिसोड"};

    private SkipButton() {
    }

    /** What the button says, "" for one without words, or null when there's none; with {@code press} it's pressed too. */
    static String find(AccessibilityService s, String app, boolean press) {
        AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            // a dialog of the system's, or another app by now
            if (root == null || !TextUtils.equals(root.getPackageName(), app)) return null;
            return find(root, app, press);
        } catch (RuntimeException e) {
            return null;
        } finally {
            drop(root);
        }
    }

    static String find(AccessibilityNodeInfo root, String app, boolean press) {
        for (String id : PlayerApps.skipIds(app)) {
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(app + ":id/" + id);
            String said = null;
            for (AccessibilityNodeInfo n : found) {
                if (said == null && n.isVisibleToUser() && hit(n, press)) said = words(n);
                drop(n);
            }
            if (said != null) return said;
        }
        long until = SystemClock.uptimeMillis() + TIME_MS;
        ArrayDeque<AccessibilityNodeInfo> left = new ArrayDeque<>();
        String said = null;
        int seen = 0;
        below(root, left);
        for (AccessibilityNodeInfo n; (n = left.poll()) != null; drop(n)) {
            if (said != null || ++seen > MAX || SystemClock.uptimeMillis() > until || !n.isVisibleToUser()) continue;
            String w = words(n);
            if (skips(w) && hit(n, press)) said = w;
            else below(n, left);
        }
        return said;
    }

    static boolean skips(String words) {
        String w = words.replace('’', '\'').toLowerCase(Locale.ROOT).replace("\u0307", "");
        if (w.isEmpty() || w.length() > LONGEST) return false;
        for (String k : WORDS) if (w.startsWith(k)) return true;
        return w.equals("skip");
    }

    private static String words(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (TextUtils.isEmpty(t)) t = n.getContentDescription();
        return t == null ? "" : t.toString().trim().replaceAll("\\s+", " ");
    }

    /** The button itself, or what holds its words; only whether there's one unless {@code press}. */
    private static boolean hit(AccessibilityNodeInfo n, boolean press) {
        AccessibilityNodeInfo at = n;
        for (int i = 0; at != null && i <= UP; i++) {
            boolean good = at.isClickable() && at.isEnabled() && (!press || at.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            AccessibilityNodeInfo up = good ? null : at.getParent();
            if (at != n) drop(at);
            if (good) return true;
            at = up;
        }
        if (at != n) drop(at);
        return false;
    }

    private static void below(AccessibilityNodeInfo n, ArrayDeque<AccessibilityNodeInfo> out) {
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo k = n.getChild(i);
            if (k != null) out.add(k);
        }
    }

    private static void drop(AccessibilityNodeInfo n) {
        if (n == null) return;
        try {
            n.recycle();
        } catch (RuntimeException ignored) {
        }
    }
}

package app.aura.home;

import android.graphics.Rect;
import android.view.View;

import java.util.List;

/**
 * Geometric focus for irregular layouts (modules of different sizes): the nearest control in the
 * pressed direction, preferring ones that line up with where you are.
 */
final class Nav {
    // View coordinates are read only on the UI thread. Reuse the two bounds on held keys.
    private static final int[] LOC = new int[2];
    private static final Rect FROM = new Rect(), CANDIDATE = new Rect();

    private Nav() { }

    static View next(List<? extends View> items, View from, int direction) {
        if (from == null) return null;
        Rect f = rect(from, FROM);
        View best = null;
        float bestScore = Float.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            View v = items.get(i);
            if (v == from || !v.isShown() || !v.isFocusable()) continue;
            Rect r = rect(v, CANDIDATE);
            float primary, ortho, drift;
            switch (direction) {
                case View.FOCUS_LEFT:
                    if (r.centerX() >= f.centerX() - 2) continue;
                    primary = Math.max(0, f.left - r.right);
                    ortho = gap(r.top, r.bottom, f.top, f.bottom);
                    drift = Math.abs(r.centerY() - f.centerY());
                    break;
                case View.FOCUS_RIGHT:
                    if (r.centerX() <= f.centerX() + 2) continue;
                    primary = Math.max(0, r.left - f.right);
                    ortho = gap(r.top, r.bottom, f.top, f.bottom);
                    drift = Math.abs(r.centerY() - f.centerY());
                    break;
                case View.FOCUS_UP:
                    if (r.centerY() >= f.centerY() - 2) continue;
                    primary = Math.max(0, f.top - r.bottom);
                    ortho = gap(r.left, r.right, f.left, f.right);
                    drift = Math.abs(r.centerX() - f.centerX());
                    break;
                default:
                    if (r.centerY() <= f.centerY() + 2) continue;
                    primary = Math.max(0, r.top - f.bottom);
                    ortho = gap(r.left, r.right, f.left, f.right);
                    drift = Math.abs(r.centerX() - f.centerX());
                    break;
            }
            float score = primary + 3f * ortho + 0.15f * drift;
            if (score < bestScore) {
                bestScore = score;
                best = v;
            }
        }
        return best;
    }

    private static float gap(int a0, int a1, int b0, int b1) {
        return Math.max(0, Math.max(a0 - b1, b0 - a1));
    }

    private static Rect rect(View v, Rect out) {
        v.getLocationInWindow(LOC);
        out.set(LOC[0], LOC[1], LOC[0] + v.getWidth(), LOC[1] + v.getHeight());
        return out;
    }
}

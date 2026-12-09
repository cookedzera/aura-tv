package app.aura.home;

import android.content.Context;

/** Wallpaper glass behind the tvOS dock: dark smoke, or a lighter frost when Home's glass is Light. */
final class DockGlass extends GlassFrame {
    DockGlass(Context context, Backdrop backdrop) {
        super(context, backdrop, 26, 0.42f);
        setLightSurface(false);
    }

    void setLightSurface(boolean light) {
        darkness = light ? 0.18f : 0.42f;
        frost = light ? 0.28f : 0.09f;
        invalidate();
    }
}

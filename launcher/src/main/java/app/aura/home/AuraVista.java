package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageView;

/** Quiet graphite surfaces. Rebuild the lighting only when the bounds or the wallpaper tint change. */
class AuraVista extends View {
    static final int INK = 0xff141519;
    private final Paint brush = new Paint(Paint.DITHER_FLAG);
    private final boolean sheet;
    private final float corner;
    private Shader light;
    private int last;

    AuraVista(Context context, boolean sheet) {
        super(context);
        this.sheet = sheet;
        corner = Ui.dpf(26);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    boolean compactPreview() { return false; }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        light = null;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        int accent = Horizon.accent();
        if (light == null || last != accent) {
            last = accent;
            if (compactPreview()) {
                light = new LinearGradient(0, 0, w, h, new int[]{
                        0xff252735, Ui.mix(0xff39324b, accent, .27f), 0xff212b41},
                        null, Shader.TileMode.CLAMP);
            } else if (sheet) {
                light = new LinearGradient(0, 0, w * .46f, h, new int[]{
                        Ui.mix(0xff1c2332, accent, .13f), 0xff191e28, INK},
                        new float[]{0, .39f, 1}, Shader.TileMode.CLAMP);
            } else {
                // Preserve a little of the underlying wallpaper on the leading edge.
                light = new RadialGradient(.06f * w, -.16f * h, w * .94f, new int[]{
                        Ui.withAlpha(Ui.mix(0xff242b46, accent, .09f), 196), 0xcc111625, 0xf4090b12},
                        new float[]{0, .6f, 1}, Shader.TileMode.CLAMP);
            }
        }
        brush.setShader(Ui.highContrast ? null : light);
        brush.setColor(Ui.highContrast ? 0xff090a0c : 0xffffffff);
        if (sheet) {
            float r = compactPreview() ? Ui.dpf(12) : corner;
            c.drawRoundRect(0, 0, w, h, r, r, brush);
        } else c.drawRect(0, 0, w, h, brush);
    }

    /** Color is a stable category cue, including while the label switches to dark ink on focus. */
    static void badge(ImageView v, int color, int inset, int radius) {
        v.setBackground(badge(color, radius));
        int pad = Ui.dp(inset);
        v.setPadding(pad, pad, pad, pad);
        v.setColorFilter(0xffffffff);
        v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static GradientDrawable badge(int color, int radius) {
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Ui.mix(color, 0xffffffff, .16f), color, Ui.mix(color, 0xff0c101d, .16f)});
        bg.setCornerRadius(Ui.dpf(radius));
        bg.setStroke(Ui.hair(), 0x38ffffff);
        return bg;
    }
}

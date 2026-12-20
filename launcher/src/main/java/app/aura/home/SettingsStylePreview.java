package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.ViewOutlineProvider;

/** A miniature home showing the selected layout. No artwork or app queries. */
final class SettingsStylePreview extends AuraVista {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path play = new Path();
    private static final int[] COLORS = {0xffff827c, 0xff70b5ef, 0xffa09fff, 0xff75d6c3, 0xffffc37f};
    private boolean dock;

    SettingsStylePreview(Context context) {
        super(context, true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Ui.dpf(12));
            }
        });
        setClipToOutline(true);
        play.moveTo(-2.5f, -4); play.lineTo(4, 0); play.lineTo(-2.5f, 4); play.close();
    }

    @Override boolean compactPreview() { return true; }

    void show(boolean dock) {
        if (this.dock == dock) return;
        this.dock = dock;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        c.save();
        c.scale(getWidth() / 220f, getHeight() / 100f);
        if (dock) {
            box(c, 9, 62, 211, 93, 9, 0x42ffffff);
            tiles(c, 16, 68, 38);
        } else {
            box(c, 9, 27, 26, 85, 8, 0x3affffff);
            paint.setColor(0xe6ffffff);
            for (int i = 0; i < 4; i++) c.drawCircle(17.5f, 37 + i * 12.5f, 2, paint);
            box(c, 36, 16, 88, 21, 3, 0xf4ffffff);
            box(c, 36, 25, 69, 27, 1, 0x9affffff);
            box(c, 36, 37, 91, 61, 5, 0xff365a7a);
            box(c, 96, 37, 151, 61, 5, 0xff825266);
            box(c, 156, 37, 206, 61, 5, 0xff444763);
            box(c, 42, 43, 47, 55, 1.5f, 0xffd7ebff);
            box(c, 50, 43, 55, 55, 1.5f, 0xffd7ebff);
            box(c, 60, 48, 83, 51, 1.5f, 0x91ffffff);
            box(c, 102, 45, 136, 48, 1, 0xf2ffffff);
            box(c, 102, 52, 123, 54, 1, 0xbaffffff);
            for (int i = 0; i < 6; i++) box(c, 165 + i * 6, 54 - (i * 7) % 13,
                    168 + i * 6, 56, 1.5f, 0xc7c1d4ff);
            tiles(c, 36, 69, 35);
        }
        c.restore();
    }

    private void tiles(Canvas c, float x, float y, int step) {
        for (int i = 0; i < COLORS.length; i++) {
            float left = x + step * i;
            box(c, left, y, left + step - 5, y + 18, 4, Ui.mix(INK, COLORS[i], .35f));
            c.save();
            c.translate(left + (step - 5) / 2f, y + 9);
            paint.setColor(COLORS[i]);
            if (i == 0) c.drawPath(play, paint);
            else if (i == 1 || i == 4) c.drawCircle(0, 0, 3.5f, paint);
            else c.drawRoundRect(-5, -2.5f, 5, 2.5f, 1.5f, 1.5f, paint);
            c.restore();
        }
    }

    private void box(Canvas c, float x, float y, float right, float bottom, float r, int color) {
        paint.setColor(color);
        c.drawRoundRect(x, y, right, bottom, r, r, paint);
    }
}

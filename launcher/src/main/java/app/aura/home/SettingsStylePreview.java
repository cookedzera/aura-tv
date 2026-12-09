package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** A static illustration of the current home layout. */
final class SettingsStylePreview extends View {
    private static final float WIDTH = 220f;
    private static final float HEIGHT = 100f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader sky = new LinearGradient(0, 0, 0, HEIGHT, 0xFF243D55, 0xFF5A7C79, Shader.TileMode.CLAMP);
    private final Path mountains = new Path();
    private boolean dock;

    SettingsStylePreview(Context context) {
        super(context);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mountains.moveTo(0, 53);
        mountains.lineTo(38, 31);
        mountains.lineTo(64, 47);
        mountains.lineTo(106, 25);
        mountains.lineTo(138, 46);
        mountains.lineTo(169, 32);
        mountains.lineTo(WIDTH, 57);
        mountains.lineTo(WIDTH, 74);
        mountains.lineTo(0, 74);
        mountains.close();
    }

    void show(boolean dock) {
        if (this.dock == dock) return;
        this.dock = dock;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float scale = Math.min(getWidth() / WIDTH, getHeight() / HEIGHT);
        canvas.save();
        canvas.translate((getWidth() - WIDTH * scale) / 2f, (getHeight() - HEIGHT * scale) / 2f);
        canvas.scale(scale, scale);
        paint.setColor(0xFFFFFFFF);
        paint.setShader(sky);
        canvas.drawRoundRect(0, 0, WIDTH, HEIGHT, 8, 8, paint);
        paint.setShader(null);
        paint.setColor(0x805C6574);
        canvas.drawPath(mountains, paint);

        if (dock) {
            rect(canvas, 12, 63, 208, 93, 6, 0x80405061);
            tiles(canvas, 19, 69, 38, 6, 5);
        } else {
            // 4-icon sidebar (2 + hairline divider + 2) matching Aura's live layout
            rect(canvas, 10, 26, 28, 89, 6, 0x80405061);
            rect(canvas, 17, 34, 21, 38, 2, 0xBFFFFFFF);
            rect(canvas, 17, 45, 21, 49, 2, 0xBFFFFFFF);
            rect(canvas, 14, 56.5f, 24, 57.5f, 0.5f, 0x55FFFFFF);
            rect(canvas, 17, 64, 21, 68, 2, 0xBFFFFFFF);
            rect(canvas, 17, 75, 21, 79, 2, 0xBFFFFFFF);
            // greeting + status pill
            rect(canvas, 38, 15, 97, 20, 2, 0xDFFFFFFF);
            rect(canvas, 170, 13, 206, 22, 4.5f, 0x70405061);
            // calm 2-card editorial split: wide Smart Stack hero + Quick Hub companion
            rect(canvas, 38, 29, 138, 56, 6, 0xB0577386);
            rect(canvas, 144, 29, 206, 56, 6, 0x90577386);
            tiles(canvas, 38, 69, 35, 5, 5);
        }
        canvas.restore();
    }

    private void tiles(Canvas canvas, float x, float y, float step, float gap, int count) {
        for (int i = 0; i < count; i++) {
            float left = x + step * i;
            rect(canvas, left, y, left + step - gap, y + 18, 4, i == 0 ? 0xC0FFFFFF : 0x707D9BAD);
        }
    }

    private void rect(Canvas canvas, float left, float top, float right, float bottom, float radius, int color) {
        paint.setColor(color);
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
    }
}

package app.aura.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Path;
import android.text.format.DateFormat;
import android.view.View;
import java.util.Date;

/** One still, time-ordered line in Control Center. Data arrives with the board's existing reads. */
final class Horizon extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String[] labels = new String[3], times = new String[3];
    private int count;
    private int draftIndex = -1;

    Horizon(Context c) {
        super(c);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setTypeface(Ui.medium);
    }

    static int accent() {
        return Ui.highContrast ? 0xffffffff : Ui.horizonTint == 0 ? 0xffffcb8e
                : Ui.mix(0xfff5efff, Ui.horizonTint | 0xff000000, .45f);
    }

    private void point(int label, long when, java.text.DateFormat fmt) {
        labels[count] = getResources().getString(label);
        times[count++] = fmt.format(new Date(when));
    }

    void bind(long now, long finishAt, long sleepAt, boolean draft) {
        count = 0;
        draftIndex = -1;
        java.text.DateFormat fmt = DateFormat.getTimeFormat(getContext());
        point(R.string.now, now, fmt);
        boolean finish = finishAt > now, sleep = sleepAt > now;
        int sleepLabel = draft ? R.string.horizon_if_set : R.string.horizon_sleep;
        if (sleep && (!finish || sleepAt < finishAt)) point(sleepLabel, sleepAt, fmt);
        if (finish) point(R.string.horizon_end, finishAt, fmt);
        if (finish && sleep && sleepAt >= finishAt) point(sleepLabel, sleepAt, fmt);
        if (draft && sleep) draftIndex = finish && sleepAt >= finishAt ? 2 : 1;
        StringBuilder description = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) description.append(", ");
            description.append(labels[i]).append(' ').append(times[i]);
        }
        setContentDescription(description.toString());
        setVisibility(count > 1 ? VISIBLE : GONE);
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        if (count < 2) return;
        float w = getWidth(), y = Ui.dpf(9), pad = Ui.dpf(5);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(Ui.dpf(1.3f));
        ink.setColor(0x79ffffff);
        c.drawLine(pad, y, w - pad, y, ink);
        for (int i = 0; i < count; i++) {
            float x = pad + (w - 2 * pad) * i / (count - 1);
            float cy = y;
            ink.setStyle(Paint.Style.FILL);
            if (i == 0) {
                ink.setColor(Ui.alpha(accent(), .24f));
                c.drawCircle(x, cy, Ui.dpf(5), ink);
            }
            if (i == draftIndex) {
                ink.setColor(AuraVista.INK);
                c.drawCircle(x, cy, Ui.dpf(3.5f), ink);
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(Ui.dpf(1.6f));
            }
            ink.setColor(i == 0 || i == draftIndex ? accent() : 0xffe7edff);
            c.drawCircle(x, cy, Ui.dpf(i == 0 || i == draftIndex ? 3.2f : 2.4f), ink);
            ink.setStyle(Paint.Style.FILL);
            ink.setTextAlign(i == 0 ? Paint.Align.LEFT : i == count - 1 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            float tx = i == 0 ? 0 : i == count - 1 ? w : x;
            ink.setTextSize(Ui.dpf(10.5f));
            float size = ink.measureText(labels[i]), max = w / count - Ui.dpf(5);
            if (size > max) ink.setTextSize(ink.getTextSize() * max / size);
            c.drawText(labels[i], tx, Ui.dpf(24), ink);
            ink.setTextSize(Ui.dpf(14));
            float timeWidth = ink.measureText(times[i]);
            if (timeWidth > max) ink.setTextSize(ink.getTextSize() * max / timeWidth);
            ink.setColor(0xffffffff);
            c.drawText(times[i], tx, Ui.dpf(42), ink);
        }
    }

    /** The Aura monogram. The ribbon folds behind the leading stroke and reappears at the foot. */
    static final class Mark extends View {
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path fold = new Path(), stroke = new Path();
        private int tint;
        private boolean warm;
        private LinearGradient silk;

        /** Its fold lit like a window, whatever Aura's colour is. */
        void warm() {
            warm = true;
            silk = new LinearGradient(45, 17, 81, 84, new int[]{0xffbe684a, 0xffffad63, 0xffffda9f},
                    new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP);
            invalidate();
        }

        Mark(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            fold.moveTo(38, 24);
            fold.cubicTo(44, 10, 59, 10, 65, 24);
            fold.lineTo(94, 84);
            fold.lineTo(78, 84);
            fold.quadTo(72, 84, 69, 77);
            fold.lineTo(46, 29);
            fold.close();
            stroke.moveTo(5, 84);
            stroke.lineTo(34, 24);
            stroke.cubicTo(40, 11, 53, 10, 61, 18);
            stroke.quadTo(55, 17, 50, 29);
            stroke.lineTo(34, 64);
            stroke.cubicTo(48, 57, 60, 59, 73, 74);
            stroke.cubicTo(56, 67, 44, 72, 31, 81);
            stroke.quadTo(27, 84, 20, 84);
            stroke.close();
        }

        @Override protected void onDraw(Canvas c) {
            int color = accent();
            if (!warm && (silk == null || tint != color)) {
                tint = color;
                silk = new LinearGradient(53, 14, 74, 85, new int[]{
                        0xff767a90, Ui.mix(color, 0xff909cd7, .5f), color},
                        null, Shader.TileMode.CLAMP);
            }
            float size = Math.min(getWidth(), getHeight());
            c.save();
            c.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
            c.scale(size / 100, size / 100);
            ink.setColor(0xffffffff);
            ink.setShader(Ui.highContrast ? null : silk);
            c.drawPath(fold, ink);
            ink.setShader(null);
            c.drawPath(stroke, ink);
            c.restore();
        }
    }
}

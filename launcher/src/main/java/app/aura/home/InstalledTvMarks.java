package app.aura.home;

import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/** Monochrome marks for the TV apps whose banners combine symbols and lettering. */
final class InstalledTvMarks {
    private InstalledTvMarks() {}

    static Tiles.Painter forPackage(String pkg) {
        if (pkg == null) return null;
        switch (pkg) {
            case "app.netmirror.newtv": return Marks.NET_MIRROR;
            case "io.gh.reisxd.tizentube.cobalt": return Marks.TIZEN_TUBE;
            case "in.startv.hotstar":
            case "in.startv.hotstartvonly": return Marks.JIO_HOTSTAR;
            default: return null;
        }
    }

    private static final class Marks {
        static final Tiles.Painter NET_MIRROR = GlassAppMark.lettering(InstalledTvMarks::netMirror, 0.94f);
        static final Tiles.Painter TIZEN_TUBE = GlassAppMark.lettering(InstalledTvMarks::tizenTube, 0.94f);
        static final Tiles.Painter JIO_HOTSTAR = GlassAppMark.lettering(InstalledTvMarks::jioHotstar, 0.98f);
    }

    private static Path netMirror() {
        // The banner's ribbon N, with NET and TV over the wide MIRROR line.
        Path logo = new Path();
        logo.moveTo(1, 63);
        logo.cubicTo(-1, 50, 2, 36, 8, 33);
        logo.cubicTo(15, 29, 19, 39, 21, 46);
        logo.cubicTo(23, 52, 25, 55, 26, 51);
        logo.cubicTo(28, 45, 23, 36, 28, 33);
        logo.cubicTo(34, 29, 36, 47, 33, 57);
        logo.cubicTo(30, 68, 22, 72, 17, 65);
        logo.cubicTo(12, 59, 11, 46, 8, 48);
        logo.cubicTo(5, 51, 9, 60, 5, 64);
        logo.quadTo(3, 67, 1, 63);
        logo.close();
        logo.addPath(letters("NET", 38, 35, 63, 45, "sans-serif-black", Typeface.NORMAL));
        logo.addPath(letters("TV", 85, 35, 99, 44, "sans-serif-black", Typeface.NORMAL));
        logo.addPath(letters("MIRROR", 38, 48, 99, 65, "sans-serif-black", Typeface.NORMAL));
        return logo;
    }

    private static Path tizenTube() {
        // Unlike YouTube's filled rectangle, this app frames its play triangle with an open circle.
        Path ring = new Path();
        ring.setFillType(Path.FillType.EVEN_ODD);
        ring.addCircle(17, 50, 16, Path.Direction.CW);
        ring.addCircle(17, 50, 12.9f, Path.Direction.CW);
        Path triangle = new Path();
        triangle.moveTo(10, 37);
        triangle.lineTo(29, 48.1f);
        triangle.quadTo(32, 50, 29, 51.9f);
        triangle.lineTo(10, 63);
        triangle.quadTo(6.5f, 65, 6.5f, 61);
        triangle.lineTo(6.5f, 39);
        triangle.quadTo(6.5f, 35, 10, 37);
        triangle.close();
        Path center = new Path();
        center.moveTo(10, 40.8f);
        center.lineTo(26, 50);
        center.lineTo(10, 59.2f);
        center.close();
        triangle.op(center, Path.Op.DIFFERENCE);
        ring.op(triangle, Path.Op.UNION);
        // the banner's small "android tv" capsule is left out: at tile size it can't be read
        ring.op(letters("TizenTube", 38, 42, 99, 58, "sans-serif", Typeface.BOLD), Path.Op.UNION);
        return ring;
    }

    private static Path jioHotstar() {
        // The long upward ray and shorter lower rays are characteristic of the Hotstar starburst.
        Path logo = new Path();
        logo.moveTo(32, 31);
        logo.lineTo(21, 48);
        logo.lineTo(27, 56);
        logo.lineTo(17, 52);
        logo.lineTo(13, 68);
        logo.lineTo(12, 53);
        logo.lineTo(3, 57);
        logo.lineTo(10, 50);
        logo.lineTo(0, 44);
        logo.lineTo(12, 47);
        logo.lineTo(11, 38);
        logo.lineTo(16, 45);
        logo.lineTo(21, 36);
        logo.lineTo(19, 45);
        logo.close();
        logo.addPath(letters("JioHotstar", 27, 42, 100, 58, "sans-serif-medium", Typeface.NORMAL));
        return logo;
    }

    private static Path letters(String label, float left, float top, float right, float bottom, String font, int style) {
        Paint paint = new Paint();
        paint.setTypeface(Typeface.create(font, style));
        paint.setTextSize(100);
        Path letters = new Path();
        paint.getTextPath(label, 0, label.length(), 0, 0, letters);
        RectF bounds = new RectF();
        letters.computeBounds(bounds, true);
        Matrix fit = new Matrix();
        fit.setRectToRect(bounds, new RectF(left, top, right, bottom), Matrix.ScaleToFit.FILL);
        letters.transform(fit);
        return letters;
    }
}

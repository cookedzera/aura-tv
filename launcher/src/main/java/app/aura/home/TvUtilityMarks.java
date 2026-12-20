package app.aura.home;

import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;

/** Glass marks for TV browsers, media players and game streaming clients. */
final class TvUtilityMarks {
    private TvUtilityMarks() { }

    static Tiles.Painter forPackage(String pkg) {
        if (pkg == null) return null;
        switch (pkg) {
            case "com.esaba.downloader": return Marks.DOWNLOADER;
            case "com.amazon.cloud9": return Marks.SILK;
            case "com.amazon.bueller.music":
            case "com.amazon.music.tv":
            case "com.amazon.mp3": return Marks.AMAZON_MUSIC;
            case "com.nvidia.geforcenow":
            case "com.nvidia.tegrazone3": return Marks.GEFORCE_NOW;
            case "com.valvesoftware.steamlink": return Marks.STEAM_LINK;
            case "org.jellyfin.androidtv": return Marks.JELLYFIN;
            case "ar.tvplayer.tv": return Marks.TIVIMATE;
            case "com.liskovsoft.smarttubetv":
            case "com.liskovsoft.smarttubetv.beta":
            case "org.smarttube.stable":
            case "org.smarttube.beta":
            case "app.smarttube.fdroid": return Marks.SMART_TUBE;
            default: return null;
        }
    }

    private static final class Marks {
        static final Tiles.Painter DOWNLOADER = GlassAppMark.centered(TvUtilityMarks::downloader, 0.65f);
        static final Tiles.Painter SILK = GlassAppMark.wordmark("silk", "sans-serif", Typeface.BOLD, 0.35f);
        static final Tiles.Painter AMAZON_MUSIC = GlassAppMark.centered(TvUtilityMarks::amazonMusic, 0.70f);
        static final Tiles.Painter GEFORCE_NOW = GlassAppMark.centered(TvUtilityMarks::nvidiaEye, 0.75f);
        static final Tiles.Painter STEAM_LINK = GlassAppMark.centered(TvUtilityMarks::steamLink, 0.66f);
        static final Tiles.Painter JELLYFIN = GlassAppMark.centered(TvUtilityMarks::jellyfin, 0.66f);
        static final Tiles.Painter TIVIMATE = GlassAppMark.centered(TvUtilityMarks::guideScreen, 0.72f);
        static final Tiles.Painter SMART_TUBE = GlassAppMark.centered(TvUtilityMarks::smartTube, 0.70f);
    }

    private static Path downloader() {
        Path p = new Path();
        p.moveTo(42, 7);
        p.lineTo(58, 7);
        p.lineTo(58, 42);
        p.lineTo(76, 42);
        p.lineTo(50, 69);
        p.lineTo(24, 42);
        p.lineTo(42, 42);
        p.close();
        p.addRoundRect(14, 79, 86, 93, 5, 5, Path.Direction.CW);
        return p;
    }

    private static Path amazonMusic() {
        Path notes = new Path();
        notes.moveTo(33, 20);
        notes.lineTo(74, 10);
        notes.lineTo(74, 46);
        notes.cubicTo(74, 54, 62, 61, 55, 56);
        notes.cubicTo(49, 51, 56, 41, 66, 42);
        notes.lineTo(66, 27);
        notes.lineTo(41, 33);
        notes.lineTo(41, 54);
        notes.cubicTo(41, 62, 29, 69, 22, 64);
        notes.cubicTo(16, 59, 23, 49, 33, 50);
        notes.close();
        Path smile = new Path();
        smile.moveTo(13, 74);
        smile.cubicTo(34, 91, 62, 92, 87, 75);
        smile.lineTo(83, 86);
        smile.moveTo(76, 74);
        smile.quadTo(82, 73, 87, 75);
        notes.addPath(roundStroke(smile, 5.5f));
        return notes;
    }

    private static Path nvidiaEye() {
        Path eye = new Path();
        // Two curves share the straight left edge of the open spiral.
        eye.moveTo(10, 50);
        eye.cubicTo(22, 36, 39, 30, 54, 32);
        eye.cubicTo(70, 34, 82, 42, 90, 52);
        eye.cubicTo(78, 68, 61, 76, 43, 75);
        eye.lineTo(43, 84);
        eye.cubicTo(66, 85, 85, 73, 97, 56);
        eye.lineTo(99, 50);
        eye.cubicTo(85, 33, 70, 24, 51, 23);
        eye.lineTo(43, 23);
        eye.lineTo(43, 16);
        eye.lineTo(35, 16);
        eye.lineTo(35, 25);
        eye.cubicTo(22, 28, 10, 36, 1, 49);
        eye.cubicTo(10, 62, 22, 70, 35, 73);
        eye.lineTo(35, 65);
        eye.cubicTo(25, 62, 17, 57, 10, 50);
        eye.close();

        eye.moveTo(27, 51);
        eye.cubicTo(33, 44, 42, 40, 52, 41);
        eye.cubicTo(63, 42, 71, 47, 75, 52);
        eye.cubicTo(67, 62, 56, 67, 43, 66);
        eye.lineTo(43, 57);
        eye.cubicTo(51, 60, 59, 57, 64, 52);
        eye.cubicTo(57, 46, 47, 46, 41, 50);
        eye.lineTo(41, 58);
        eye.cubicTo(35, 57, 30, 54, 27, 51);
        eye.close();
        return eye;
    }

    private static Path guideScreen() {
        Path guide = new Path();
        guide.setFillType(Path.FillType.EVEN_ODD);
        guide.addRoundRect(11, 26, 89, 84, 8, 8, Path.Direction.CW);
        guide.addRoundRect(17, 32, 83, 78, 3, 3, Path.Direction.CW);
        guide.addRoundRect(23, 16, 77, 21, 2.5f, 2.5f, Path.Direction.CW);
        guide.addRoundRect(24, 39, 36, 48, 2, 2, Path.Direction.CW);
        guide.addRoundRect(40, 39, 76, 48, 2, 2, Path.Direction.CW);
        guide.addRoundRect(24, 51, 36, 60, 2, 2, Path.Direction.CW);
        guide.addRoundRect(40, 51, 56, 60, 2, 2, Path.Direction.CW);
        guide.addRoundRect(60, 51, 76, 60, 2, 2, Path.Direction.CW);
        guide.addRoundRect(24, 63, 36, 72, 2, 2, Path.Direction.CW);
        guide.addRoundRect(40, 63, 66, 72, 2, 2, Path.Direction.CW);
        guide.addRoundRect(70, 63, 76, 72, 2, 2, Path.Direction.CW);
        return guide;
    }

    private static Path smartTube() {
        Path tv = new Path();
        tv.setFillType(Path.FillType.EVEN_ODD);
        tv.addRoundRect(5, 26, 95, 79, 12, 12, Path.Direction.CW);
        tv.addRoundRect(11, 32, 89, 73, 6, 6, Path.Direction.CW);
        tv.moveTo(43, 39);
        tv.quadTo(40, 37, 40, 41);
        tv.lineTo(40, 64);
        tv.quadTo(40, 68, 43, 66);
        tv.lineTo(62, 55);
        tv.quadTo(67, 52.5f, 62, 50);
        tv.close();
        Path details = new Path();
        details.moveTo(40, 14);
        details.lineTo(50, 22);
        details.lineTo(61, 11);
        details.moveTo(34, 88);
        details.lineTo(66, 88);
        tv.addPath(roundStroke(details, 5));
        return tv;
    }

    private static Path roundStroke(Path segments, float width) {
        Paint paint = new Paint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path outline = new Path();
        paint.getFillPath(segments, outline);
        return outline;
    }

    private static Path steamLink() {
        Path p = new Path();
        p.moveTo(9, 55);
        p.lineTo(31, 64);
        p.lineTo(53, 43);
        p.lineTo(73, 60);
        p.lineTo(46, 82);
        p.lineTo(8, 67);
        p.close();

        Path joints = new Path();
        joints.addCircle(70, 37, 24, Path.Direction.CW);
        joints.addCircle(37, 74, 16, Path.Direction.CW);
        p.op(joints, Path.Op.UNION);

        Path cutouts = new Path();
        cutouts.addCircle(70, 37, 15, Path.Direction.CW);
        cutouts.addCircle(37, 74, 8, Path.Direction.CW);
        p.op(cutouts, Path.Op.DIFFERENCE);
        return p;
    }

    private static Path jellyfin() {
        Path p = new Path();
        p.setFillType(Path.FillType.EVEN_ODD);
        roundedTriangle(p, 8, 92, 7, 93, 13);
        roundedTriangle(p, 23, 77, 23, 80, 8);
        roundedTriangle(p, 37, 63, 49, 69, 5);
        return p;
    }

    private static void roundedTriangle(Path p, float left, float right, float top, float bottom, float radius) {
        p.moveTo(50 - radius * 0.6f, top + radius);
        p.quadTo(50, top, 50 + radius * 0.6f, top + radius);
        p.lineTo(right - radius * 0.3f, bottom - radius);
        p.quadTo(right, bottom, right - radius, bottom);
        p.lineTo(left + radius, bottom);
        p.quadTo(left, bottom, left + radius * 0.3f, bottom - radius);
        p.close();
    }

}

package app.aura.home;

import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/** Compact ivory marks for the streaming packages recognized by the launcher. */
final class TvStreamingMarks {
    private TvStreamingMarks() {}

    static Tiles.Painter forPackage(String pkg) {
        if (pkg == null) return null;
        switch (pkg) {
            case "com.netflix.ninja":
            case "com.netflix.mediaclient": return Marks.NETFLIX;
            case "com.amazon.amazonvideo.livingroom":
            case "com.amazon.avod":
            case "com.amazon.avod.thirdpartyclient": return Marks.PRIME_VIDEO;
            case "com.google.android.youtube.tv":
            case "com.amazon.firetv.youtube":
            case "com.google.android.youtube": return Marks.YOUTUBE;
            case "com.google.android.youtube.tvmusic": return Marks.YOUTUBE_MUSIC;
            case "com.google.android.youtube.tvkids":
            case "com.google.android.apps.youtube.kids": return Marks.YOUTUBE_KIDS;
            case "com.google.android.youtube.tvunplugged":
            case "com.google.android.apps.youtube.unplugged": return Marks.YOUTUBE_TV;
            case "com.disney.disneyplus": return Marks.DISNEY_PLUS;
            case "com.hulu.livingroomplus": return Marks.HULU;
            case "com.wbd.stream":
            case "com.hbo.hbonow": return Marks.HBO_MAX;
            case "com.apple.atve.androidtv.appletv": return Marks.APPLE_TV;
            case "com.crunchyroll.crunchyroid": return Marks.CRUNCHYROLL;
            case "com.tubitv": return Marks.TUBI;
            case "tv.pluto.android": return Marks.PLUTO_TV;
            case "com.peacocktv.peacockandroid":
            case "com.peacock.peacockfiretv": return Marks.PEACOCK;
            case "com.cbs.ott":
            case "com.cbs.ca": return Marks.PARAMOUNT_PLUS;
            case "com.roku.web.trc": return Marks.ROKU_CHANNEL;
            case "com.mxtech.videoplayer.television": return Marks.MX_PLAYER;
            default: return null;
        }
    }

    private static final class Marks {
        static final Tiles.Painter NETFLIX = GlassAppMark.centered(TvStreamingMarks::netflix, 0.66f);
        static final Tiles.Painter PRIME_VIDEO = GlassAppMark.lettering(TvStreamingMarks::primeVideo, 0.92f);
        static final Tiles.Painter YOUTUBE = GlassAppMark.centered(TvStreamingMarks::youtube, 0.76f);
        static final Tiles.Painter YOUTUBE_MUSIC = GlassAppMark.centered(TvStreamingMarks::youtubeMusic, 0.61f);
        static final Tiles.Painter YOUTUBE_KIDS = GlassAppMark.lettering(TvStreamingMarks::youtubeKids, 0.92f);
        static final Tiles.Painter YOUTUBE_TV = GlassAppMark.lettering(TvStreamingMarks::youtubeTv, 0.86f);
        static final Tiles.Painter DISNEY_PLUS = GlassAppMark.lettering(TvStreamingMarks::disneyPlus, 0.89f);
        static final Tiles.Painter HULU = GlassAppMark.wordmark("hulu", "sans-serif-black", Typeface.NORMAL, 0.34f);
        static final Tiles.Painter HBO_MAX = GlassAppMark.lettering(TvStreamingMarks::hboMax, 0.75f);
        static final Tiles.Painter APPLE_TV = GlassAppMark.lettering(TvStreamingMarks::appleTv, 0.77f);
        static final Tiles.Painter CRUNCHYROLL = GlassAppMark.centered(TvStreamingMarks::crunchyroll, 0.60f);
        static final Tiles.Painter TUBI = GlassAppMark.wordmark("tubi", "sans-serif-black", Typeface.NORMAL, 0.34f);
        static final Tiles.Painter PLUTO_TV = GlassAppMark.lettering(TvStreamingMarks::plutoTv, 0.91f);
        static final Tiles.Painter PEACOCK = GlassAppMark.lettering(TvStreamingMarks::peacock, 0.91f);
        static final Tiles.Painter PARAMOUNT_PLUS = GlassAppMark.lettering(TvStreamingMarks::paramountPlus, 0.83f);
        static final Tiles.Painter ROKU_CHANNEL = GlassAppMark.lettering(TvStreamingMarks::rokuChannel, 0.86f);
        static final Tiles.Painter MX_PLAYER = GlassAppMark.lettering(TvStreamingMarks::mxPlayer, 0.90f);
    }

    private static Path netflix() {
        Path n = new Path();
        n.moveTo(20, 2);
        n.lineTo(40, 2);
        n.lineTo(61, 55);
        n.lineTo(61, 2);
        n.lineTo(80, 2);
        n.lineTo(80, 98);
        n.quadTo(69, 96, 60, 95);
        n.lineTo(39, 43);
        n.lineTo(39, 95);
        n.quadTo(29, 96, 20, 98);
        n.close();
        return n;
    }

    private static Path youtube() {
        Path player = new Path();
        player.setFillType(Path.FillType.EVEN_ODD);
        player.addRoundRect(2, 17, 98, 83, 18, 18, Path.Direction.CW);
        playTriangle(player, 40, 33, 68, 67);
        return player;
    }

    private static Path youtubeMusic() {
        Path player = new Path();
        player.setFillType(Path.FillType.EVEN_ODD);
        player.addCircle(50, 50, 50, Path.Direction.CW);
        player.addCircle(50, 50, 34, Path.Direction.CW);
        playTriangle(player, 42, 32, 69, 68);
        return player;
    }

    private static Path youtubeKids() {
        Path player = new Path();
        player.setFillType(Path.FillType.EVEN_ODD);
        player.moveTo(9, 35);
        player.lineTo(44, 31);
        player.quadTo(51, 30, 53, 38);
        player.lineTo(56, 60);
        player.quadTo(57, 67, 50, 68);
        player.lineTo(11, 70);
        player.quadTo(4, 70, 4, 63);
        player.lineTo(3, 44);
        player.quadTo(2, 37, 9, 35);
        player.close();
        playTriangle(player, 25, 42, 40, 59);
        player.addPath(text("Kids", "sans-serif-black", Typeface.NORMAL, 61, 40, 99, 62));
        return player;
    }

    private static Path youtubeTv() {
        Path screen = new Path();
        screen.addRoundRect(3, 28, 63, 72, 6, 6, Path.Direction.CW);
        screen.addRoundRect(8, 33, 58, 67, 3, 3, Path.Direction.CCW);
        playTriangle(screen, 27, 40, 43, 60);
        screen.addPath(text("TV", "sans-serif-condensed", Typeface.BOLD, 70, 37, 98, 63));
        return screen;
    }

    private static void playTriangle(Path path, float left, float top, float right, float bottom) {
        path.moveTo(left, top);
        path.lineTo(right, (top + bottom) / 2f);
        path.lineTo(left, bottom);
        path.close();
    }

    private static Path primeVideo() {
        Path logo = text("prime video", "sans-serif-medium", Typeface.NORMAL, 2, 26, 98, 58);
        Path smile = new Path();
        smile.moveTo(25, 60);
        smile.cubicTo(43, 71, 63, 71, 81, 60);
        Path tip = new Path();
        tip.moveTo(73, 58);
        tip.quadTo(78, 57, 83, 58);
        tip.quadTo(83, 63, 79, 68);
        Path arrow = stroke(smile, 4);
        arrow.op(stroke(tip, 4), Path.Op.UNION);
        logo.addPath(arrow);
        return logo;
    }

    private static Path disneyPlus() {
        Path logo = text("Disney", "cursive", Typeface.BOLD, 2, 36, 79, 76);
        Path arch = new Path();
        arch.moveTo(16, 35);
        arch.cubicTo(32, 15, 73, 12, 91, 34);
        logo.addPath(stroke(arch, 3.4f));
        logo.addRoundRect(81, 47, 99, 51, 1, 1, Path.Direction.CW);
        logo.addRoundRect(88, 40, 92, 58, 1, 1, Path.Direction.CW);
        return logo;
    }

    private static Path hboMax() {
        Path logo = text("HB", "sans-serif-black", Typeface.NORMAL, 8, 8, 54, 45);
        logo.addCircle(74, 26.5f, 18.5f, Path.Direction.CW);
        logo.addCircle(74, 26.5f, 11.2f, Path.Direction.CCW);
        logo.addCircle(74, 26.5f, 7.2f, Path.Direction.CW);
        logo.addPath(text("max", "sans-serif", Typeface.BOLD, 4, 50, 96, 92));
        return logo;
    }

    private static Path appleTv() {
        Path logo = new Path();
        logo.moveTo(21, 37);
        logo.cubicTo(30, 35, 34, 28, 33, 21);
        logo.cubicTo(27, 22, 21, 28, 21, 37);
        logo.close();
        logo.moveTo(21, 41);
        logo.cubicTo(27, 41, 29, 37, 36, 39);
        logo.cubicTo(39, 39, 42, 41, 44, 44);
        logo.cubicTo(34, 49, 35, 61, 45, 65);
        logo.cubicTo(43, 71, 39, 79, 34, 80);
        logo.cubicTo(29, 81, 27, 77, 22, 78);
        logo.cubicTo(17, 78, 14, 82, 10, 79);
        logo.cubicTo(1, 72, -3, 54, 4, 45);
        logo.cubicTo(8, 38, 15, 37, 21, 41);
        logo.close();
        logo.addPath(text("tv", "sans-serif-medium", Typeface.NORMAL, 49, 39, 99, 79));
        return logo;
    }

    private static Path crunchyroll() {
        Path logo = new Path();
        logo.moveTo(97, 67);
        logo.cubicTo(90, 85, 72, 97, 50, 97);
        logo.cubicTo(23, 97, 2, 76, 2, 50);
        logo.cubicTo(2, 22, 23, 3, 50, 3);
        logo.cubicTo(68, 3, 83, 11, 92, 23);
        logo.cubicTo(72, 11, 44, 20, 35, 41);
        logo.cubicTo(25, 63, 42, 84, 63, 84);
        logo.cubicTo(78, 84, 89, 77, 97, 67);
        logo.close();
        logo.addCircle(65, 56, 17, Path.Direction.CW);
        return logo;
    }

    private static Path plutoTv() {
        Path logo = text("pluto", "sans-serif-black", Typeface.NORMAL, 1, 31, 67, 69);
        logo.addPath(text("tv", "sans-serif", Typeface.BOLD, 70, 40, 99, 70));
        return logo;
    }

    private static Path peacock() {
        Path logo = text("peacock", "sans-serif-black", Typeface.NORMAL, 3, 36, 84, 64);
        for (int dot = 0; dot < 6; dot++) logo.addCircle(92, 29 + dot * 8.4f, 2.6f, Path.Direction.CW);
        return logo;
    }

    private static Path paramountPlus() {
        Path logo = new Path();
        for (int star = 0; star < 13; star++) {
            double angle = Math.toRadians(195 + star * 12.5);
            logo.addCircle(50 + 36 * (float) Math.cos(angle), 49 + 36 * (float) Math.sin(angle), 1.65f, Path.Direction.CW);
        }
        Path mountain = new Path();
        mountain.moveTo(17, 63);
        mountain.lineTo(31, 50);
        mountain.lineTo(37, 42);
        mountain.lineTo(42, 44);
        mountain.lineTo(51, 26);
        mountain.lineTo(57, 38);
        mountain.lineTo(62, 40);
        mountain.lineTo(67, 50);
        mountain.lineTo(81, 63);
        mountain.close();
        Path snow = new Path();
        snow.moveTo(51, 35);
        snow.lineTo(55, 43);
        snow.lineTo(62, 47);
        snow.lineTo(66, 54);
        snow.lineTo(57, 49);
        snow.lineTo(49, 54);
        snow.lineTo(50, 46);
        snow.lineTo(43, 47);
        snow.close();
        mountain.op(snow, Path.Op.DIFFERENCE);
        logo.addPath(mountain);
        logo.addPath(text("Paramount+", "sans-serif-medium", Typeface.ITALIC, 3, 68, 97, 89));
        return logo;
    }

    private static Path rokuChannel() {
        Path logo = text("Roku", "sans-serif-black", Typeface.NORMAL, 8, 25, 92, 61);
        logo.addPath(text("CHANNEL", "sans-serif-condensed", Typeface.BOLD, 12, 65, 88, 78));
        return logo;
    }

    private static Path mxPlayer() {
        Path logo = new Path();
        logo.addCircle(24, 50, 22, Path.Direction.CW);
        logo.addCircle(24, 50, 17.5f, Path.Direction.CCW);
        playTriangle(logo, 20, 40, 33, 60);
        logo.addPath(text("MX", "sans-serif-black", Typeface.NORMAL, 51, 29, 98, 56));
        logo.addPath(text("PLAYER", "sans-serif-condensed", Typeface.BOLD, 51, 60, 98, 72));
        return logo;
    }

    private static Path text(String word, String family, int style, float left, float top, float right, float bottom) {
        Paint paint = new Paint();
        paint.setTextSize(100);
        paint.setTypeface(Typeface.create(family, style));
        Path text = new Path();
        paint.getTextPath(word, 0, word.length(), 0, 0, text);
        RectF bounds = new RectF();
        text.computeBounds(bounds, true);
        Matrix scale = new Matrix();
        scale.setRectToRect(bounds, new RectF(left, top, right, bottom), Matrix.ScaleToFit.CENTER);
        text.transform(scale);
        return text;
    }

    private static Path stroke(Path centerLine, float width) {
        Paint paint = new Paint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path fill = new Path();
        paint.getFillPath(centerLine, fill);
        return fill;
    }
}

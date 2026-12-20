package app.aura.home;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/** Compact app symbols painted as ivory silhouettes with transparent cutouts. */
final class GlassAppMark {
    private GlassAppMark() {}

    static Tiles.Painter forPackage(String pkg) {
        if (pkg == null) return null;
        switch (pkg) {
            case "com.cxinventor.file.explorer": return Marks.CX;
            case "com.spotify.music":
            case "com.spotify.tv.android": return Marks.SPOTIFY;
            case "org.videolan.vlc": return Marks.VLC;
            case "org.xbmc.kodi": return Marks.KODI;
            case "com.plexapp.android": return Marks.PLEX;
            case "com.android.vending": return Marks.PLAY_STORE;
            case "com.sonyliv": return Marks.SONY_LIV;
            case "com.graymatrix.did": return Marks.ZEE5;
            default:
                Tiles.Painter streaming = TvStreamingMarks.forPackage(pkg);
                if (streaming != null) return streaming;
                Tiles.Painter utility = TvUtilityMarks.forPackage(pkg);
                return utility != null ? utility : InstalledTvMarks.forPackage(pkg);
        }
    }

    private static final class Marks {
        static final Tiles.Painter CX = centered(GlassAppMark::folder, 0.66f);
        static final Tiles.Painter SPOTIFY = centered(GlassAppMark::spotify, 0.60f);
        static final Tiles.Painter VLC = centered(GlassAppMark::cone, 0.63f);
        static final Tiles.Painter KODI = centered(GlassAppMark::kodi, 0.59f);
        static final Tiles.Painter PLEX = centered(GlassAppMark::plex, 0.56f);
        static final Tiles.Painter PLAY_STORE = centered(GlassAppMark::playStore, 0.58f);
        static final Tiles.Painter SONY_LIV = lettering(GlassAppMark::sonyLiv, 0.84f);
        static final Tiles.Painter ZEE5 = lettering(GlassAppMark::zee5, 0.83f);
    }

    // Shared geometry stays read-only. A worker painting Aurora must never recolor
    // the same logo in a Glass card or media shelf.
    private static final class DefaultInk {
        static final Paint IVORY = new Paint(Paint.ANTI_ALIAS_FLAG);
        static { IVORY.setColor(0xFFFCFBF8); }
    }

    interface Symbol extends Tiles.Painter {
        void draw(Canvas canvas, int width, int height, Paint ink);

        @Override
        default void paint(Canvas canvas, int width, int height) {
            draw(canvas, width, height, DefaultInk.IVORY);
        }
    }

    /** A complete name or lockup. Never typeset the app name a second time beside it. */
    interface Lettering extends Symbol {}

    static Lettering lettering(Shape shape, float fraction) {
        Symbol symbol = centered(shape, fraction);
        return symbol::draw;
    }

    /** A mark's outline, worked out when it's first needed. */
    interface Shape {
        Path outline();
    }

    /**
     * An outline kept once made. Made as its first tile is painted, which is on the painter thread:
     * every mark used to be worked out together, on the main thread, as home first came up, most of
     * them for apps that aren't on the TV.
     */
    private static final class Outline {
        private final Shape shape;
        private final RectF bounds = new RectF();
        private volatile Path path;

        Outline(Shape shape) {
            this.shape = shape;
        }

        Path path() {
            Path made = path;
            if (made != null) return made;
            synchronized (this) {
                if (path == null) {
                    made = shape.outline();
                    made.computeBounds(bounds, true);
                    path = made;
                }
                return path;
            }
        }
    }

    static Symbol centered(Shape shape, float fraction) {
        Outline mark = new Outline(shape);
        // Marks share a 100-unit square and fit the shorter side of the tile, including square tiles.
        return (canvas, width, height, ink) -> {
            if (width <= 0 || height <= 0) return;
            float size = Math.min(width, height) * fraction;
            int saved = canvas.save();
            canvas.translate((width - size) / 2f, (height - size) / 2f);
            canvas.scale(size / 100f, size / 100f);
            canvas.drawPath(mark.path(), ink);
            canvas.restoreToCount(saved);
        };
    }

    /** Fit the ink itself so wide names have clear margins on both TV and square tiles. */
    static Symbol wordmark(String text, String family, int style, float heightFraction) {
        Outline word = new Outline(() -> {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setTypeface(Typeface.create(family, style));
            paint.setTextSize(100f);
            Path ink = new Path();
            paint.getTextPath(text, 0, text.length(), 0, 0, ink);
            return ink;
        });
        return (Lettering) (canvas, width, height, color) -> {
            if (width <= 0 || height <= 0) return;
            Path ink = word.path();
            RectF bounds = word.bounds;
            if (bounds.isEmpty()) return;
            float scale = Math.min(width * 0.78f / bounds.width(), height * heightFraction / bounds.height());
            int saved = canvas.save();
            canvas.translate(width * 0.5f, height * 0.5f);
            canvas.scale(scale, scale);
            canvas.translate(-bounds.centerX(), -bounds.centerY());
            canvas.drawPath(ink, color);
            canvas.restoreToCount(saved);
        };
    }

    private static Path folder() {
        Path folder = new Path();
        folder.moveTo(9, 14);
        folder.lineTo(34, 14);
        folder.quadTo(38, 14, 41, 18);
        folder.lineTo(49, 27);
        folder.lineTo(91, 27);
        folder.quadTo(100, 27, 100, 36);
        folder.lineTo(100, 77);
        folder.quadTo(100, 86, 91, 86);
        folder.lineTo(9, 86);
        folder.quadTo(0, 86, 0, 77);
        folder.lineTo(0, 23);
        folder.quadTo(0, 14, 9, 14);
        folder.close();

        Path letters = new Path();
        letters.moveTo(45, 47);
        letters.cubicTo(39, 39, 24, 42, 23, 55);
        letters.cubicTo(22, 67, 35, 74, 45, 65);
        appendCutout(folder, letters, 7);

        letters.reset();
        letters.moveTo(57, 45);
        letters.lineTo(77, 68);
        Path cross = new Path();
        cross.moveTo(77, 45);
        cross.lineTo(57, 68);
        // Union the two strokes before cutting out the X so its crossing stays transparent.
        Path x = stroke(letters, 7);
        x.op(stroke(cross, 7), Path.Op.UNION);
        folder.op(x, Path.Op.DIFFERENCE);
        return folder;
    }

    private static Path spotify() {
        Path disc = new Path();
        disc.addCircle(50, 50, 50, Path.Direction.CW);
        Path waves = new Path();
        waves.moveTo(22, 38);
        waves.cubicTo(42, 32, 66, 35, 80, 44);
        appendCutout(disc, waves, 9);
        waves.reset();
        waves.moveTo(25, 53);
        waves.cubicTo(43, 48, 61, 51, 74, 59);
        appendCutout(disc, waves, 7);
        waves.reset();
        waves.moveTo(28, 67);
        waves.cubicTo(42, 63, 57, 65, 68, 72);
        appendCutout(disc, waves, 6);
        return disc;
    }

    private static Path cone() {
        Path cone = new Path();
        cone.moveTo(44, 6);
        cone.quadTo(50, 1, 56, 6);
        cone.lineTo(78, 79);
        cone.lineTo(22, 79);
        cone.close();
        Path bands = new Path();
        bands.addRect(18, 34, 82, 44, Path.Direction.CW);
        bands.addRect(18, 57, 82, 66, Path.Direction.CW);
        cone.op(bands, Path.Op.DIFFERENCE);
        cone.addRoundRect(7, 83, 93, 96, 4, 4, Path.Direction.CW);
        return cone;
    }

    private static Path kodi() {
        // Kodi's faceted diamond: a tall left half, and the right half cut into two facets
        Path logo = new Path();
        logo.moveTo(3, 50);
        logo.lineTo(46, 7);
        logo.lineTo(46, 93);
        logo.close();
        logo.moveTo(54, 7);
        logo.lineTo(93, 46);
        logo.lineTo(54, 46);
        logo.close();
        logo.moveTo(54, 54);
        logo.lineTo(93, 54);
        logo.lineTo(54, 93);
        logo.close();
        return logo;
    }

    private static Path plex() {
        Path chevron = new Path();
        chevron.moveTo(19, 0);
        chevron.lineTo(49, 0);
        chevron.lineTo(81, 50);
        chevron.lineTo(49, 100);
        chevron.lineTo(19, 100);
        chevron.lineTo(51, 50);
        chevron.close();
        return chevron;
    }

    private static Path playStore() {
        Path play = new Path();
        play.moveTo(11, 7);
        play.quadTo(8, 8, 8, 13);
        play.lineTo(8, 87);
        play.quadTo(8, 92, 11, 93);
        play.lineTo(49, 50);
        play.close();
        play.moveTo(17, 5);
        play.lineTo(72, 35);
        play.lineTo(54, 47);
        play.close();
        play.moveTo(17, 95);
        play.lineTo(54, 53);
        play.lineTo(72, 65);
        play.close();
        play.moveTo(58, 50);
        play.lineTo(77, 38);
        play.lineTo(91, 46);
        play.quadTo(97, 50, 91, 54);
        play.lineTo(77, 62);
        play.close();
        return play;
    }

    private static Path sonyLiv() {
        Path logo = new Path();
        Paint type = new Paint();
        type.setTextAlign(Paint.Align.CENTER);
        type.setTypeface(Typeface.create("serif", Typeface.BOLD));
        type.setTextSize(20);
        type.getTextPath("SONY", 0, 4, 50, 33, logo);
        type.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        type.setTextSize(61);
        Path liv = new Path();
        type.getTextPath("liv", 0, 3, 50, 80, liv);
        logo.addPath(liv);
        return logo;
    }

    private static Path zee5() {
        Path logo = new Path();
        // The concentric arcs sit to the left of the lettering and leave it clear at tile size.
        for (int i = 0; i < 3; i++) {
            float radius = 28 - i * 6;
            Path arc = new Path();
            arc.addArc(new RectF(32 - radius, 50 - radius, 32 + radius, 50 + radius), 115, 130);
            logo.addPath(stroke(arc, 2.6f));
        }
        Paint type = new Paint();
        type.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        type.setTextSize(32);
        Path name = new Path();
        type.getTextPath("ZEE5", 0, 4, 23, 61, name);
        logo.addPath(name);
        return logo;
    }

    private static void appendCutout(Path shape, Path line, float width) {
        shape.op(stroke(line, width), Path.Op.DIFFERENCE);
    }

    private static Path stroke(Path line, float width) {
        Paint outline = new Paint();
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(width);
        outline.setStrokeCap(Paint.Cap.ROUND);
        outline.setStrokeJoin(Paint.Join.ROUND);
        Path filled = new Path();
        outline.getFillPath(line, filled);
        return filled;
    }
}

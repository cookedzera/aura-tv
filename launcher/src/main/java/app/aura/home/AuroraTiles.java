package app.aura.home;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;


/** Quiet, opaque twilight tiles with a spot of each app's own color; wordmarks fill a wide tile. */
final class AuroraTiles {
    private AuroraTiles() {}

    /** The mark alone, for over a show's picture in a {@link LiveTile}. */
    static Tiles.Painter floatingMark(AppRepo.App app) {
        return new AppLogo(app, HomeGrid.SMALL, true, true);
    }

    static Tiles.Painter forApp(AppRepo.App app) {
        return forApp(app, HomeGrid.SMALL);
    }

    static Tiles.Painter forApp(AppRepo.App app, int span) {
        Tiles.Painter mark = new AppLogo(app, span, true, true);
        return (c, w, h) -> {
            if (w <= 0 || h <= 0) return;
            int color = accent(app);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            paint.setShader(surface(w, h, color));
            c.drawRect(0, 0, w, h, paint);
            // Whisper-quiet natural top skylight thickness so tiles feel dimensional instead of flat.
            paint.setShader(new LinearGradient(0, 0, 0, h * 0.42f, 0x10FFF8F0, 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.42f, paint);
            mark.paint(c, w, h);
        };
    }

    static void drawSymbol(Canvas c, GlassAppMark.Symbol symbol, int w, int h, int color,
                           AppLogo logo) {
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (Ui.highContrast) {
            ink.setColor(0xFFFCFBF8);
            symbol.draw(c, w, h, ink);
            return;
        }
        if (logo.youtube()) {
            ink.setColor(0xFFFFFAF5);
            c.drawRect(w * .39f, h * .36f, w * .66f, h * .64f, ink);
            ink.setColor(0xFFFF323E);
            symbol.draw(c, w, h, ink);
            return;
        }
        if (logo.vlc()) {
            int save = c.save();
            c.translate(.185f * w, .185f * h);
            c.scale(w * .0063f, h * .0063f);
            Path bands = new Path();
            bands.moveTo(49, 27);
            bands.lineTo(62, 26);
            bands.lineTo(75, 70);
            bands.lineTo(25, 70);
            bands.lineTo(38, 26);
            bands.close();
            ink.setColor(0xFFFFFAF5);
            c.drawPath(bands, ink);
            c.restoreToCount(save);
        }
        if (logo.netflix()) {
            ink.setColor(color);
            symbol.draw(c, w, h, ink);
            // The two upright strokes sit behind the diagonal ribbon.
            int save = c.save();
            c.translate(.17f * w, .17f * h);
            c.scale(w * .0066f, h * .0066f);
            Path folds = new Path();
            folds.moveTo(20, 2);
            folds.lineTo(39, 43);
            folds.lineTo(39, 95);
            folds.quadTo(29, 96, 20, 98);
            folds.close();
            folds.moveTo(61, 2);
            folds.lineTo(80, 2);
            folds.lineTo(80, 98);
            folds.lineTo(61, 55);
            folds.close();
            ink.setShader(new LinearGradient(20, 0, 80, 0,
                    new int[]{0xFFE21B34, 0xFF9F1025, 0xFF9F1025, 0xFFE21B34},
                    new float[]{0, .32f, .68f, 1}, Shader.TileMode.CLAMP));
            c.drawPath(folds, ink);
            c.restoreToCount(save);
            return;
        }
        if (logo.prime()) {
            // Authentic two-tone Prime Video: crisp warm-ivory lettering + luminous Prime azure smile.
            int sq = Math.min(w, h);
            float splitY = (h - sq) * 0.5f + sq * 0.53f; // between the p's tail and the arrow's tip
            int s1 = c.save();
            c.clipRect(0f, 0f, w, splitY);
            ink.setColor(0xFFFFFAF5);
            symbol.draw(c, w, h, ink);
            c.restoreToCount(s1);

            int s2 = c.save();
            c.clipRect(0f, splitY, w, h);
            ink.setColor(0xFF56C6FF);
            symbol.draw(c, w, h, ink);
            c.restoreToCount(s2);
            return;
        }
        if (logo.hotstar()) {
            // Authentic two-tone JioHotstar: luminous azure starburst + crisp warm-ivory lettering.
            int sq = Math.min(w, h);
            float ox = (w - sq) * 0.5f, oy = (h - sq) * 0.5f;
            Path star = new Path();
            star.moveTo(ox, oy);
            star.lineTo(ox + sq * 0.34f, oy);
            star.lineTo(ox + sq * 0.34f, oy + sq * 0.415f);
            star.lineTo(ox + sq * 0.268f, oy + sq * 0.415f);
            star.lineTo(ox + sq * 0.268f, oy + sq);
            star.lineTo(ox, oy + sq);
            star.close();

            int s1 = c.save();
            c.clipPath(star);
            ink.setColor(0xFF5EC2FF);
            symbol.draw(c, w, h, ink);
            c.restoreToCount(s1);

            Path text = new Path();
            text.addRect(0f, 0f, w, h, Path.Direction.CW);
            text.op(star, Path.Op.DIFFERENCE);
            int s2 = c.save();
            c.clipPath(text);
            ink.setColor(0xFFFFFAF5);
            symbol.draw(c, w, h, ink);
            c.restoreToCount(s2);
            return;
        }
        ink.setColor(color);
        symbol.draw(c, w, h, ink);
    }



    /** A single opaque fill. Widgets retain it between updates and cards bake it into their art. */
    static Shader surface(int w, int h, int color) {
        int ink = color | 0xFF000000;
        return new LinearGradient(0, 0, w * 0.42f, h,
                Ui.mix(0xFF141622, ink, 0.23f), Ui.mix(0xFF0C0E16, ink, 0.036f), Shader.TileMode.CLAMP);
    }

    /** Anchor lookalike reds, blues, and Indian streaming marks; other apps inherit their Repo accent. */
    static int accent(AppRepo.App app) {
        switch (app.pkg == null ? "" : app.pkg) {
            case "com.netflix.ninja":
            case "com.netflix.mediaclient": return 0xFFFF5362;
            case "com.amazon.avod":
            case "com.amazon.avod.thirdpartyclient":
            case "com.amazon.amazonvideo.livingroom": return 0xFF6ECBFF;
            case "com.google.android.youtube.tv":
            case "com.amazon.firetv.youtube":
            case "com.google.android.youtube": return 0xFFFF6456;
            case "com.spotify.music":
            case "com.spotify.tv.android": return 0xFF55E39B;
            case "com.disney.disneyplus": return 0xFFB6D6FF;
            case "com.apple.atve.androidtv.appletv": return 0xFFF6F1EB;
            case "org.jellyfin.androidtv": return 0xFFCBA4FF;
            case "com.plexapp.android": return 0xFFFFC15C;
            case "com.wbd.stream":
            case "com.hbo.hbonow": return 0xFFBEB6FF;
            case "org.videolan.vlc": return 0xFFFFA05E;
            case "in.startv.hotstar":
            case "in.startv.hotstartvonly": return 0xFF5EC2FF;
            case "com.sonyliv": return 0xFFFFF5EB;
            case "com.graymatrix.did": return 0xFFD4B8FF;
            default:
                float[] hsv = new float[3];
                Color.colorToHSV(app.color, hsv);
                if (hsv[1] < 0.2f) return 0xFFDAE3F6;
                hsv[1] = 0.53f;
                hsv[2] = 1f;
                return Color.HSVToColor(hsv);
        }
    }
}

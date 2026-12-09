package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LightingColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.media.ExifInterface;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Photographs and GIFs sent from a phone: sized for the TV, filed with a title, and shown ahead of
 * everything else in the rotation. A portrait shot isn't cropped to a sliver: it sits whole on a
 * blurred, enlarged copy of itself. GIFs are kept as they are and play on the wall.
 */
final class Mine {
    private static final String DIR = "mine", INDEX = "index.json";
    /** How many photos the TV keeps: the choices offered, and the one taken until you choose. */
    static final int[] KEEP_CHOICES = {60, 120, 250};
    static final int KEEP = KEEP_CHOICES[0];
    private static final String KEEP_KEY = "photos_keep";
    /** Roughly what one stored photo and its thumbnail take, for the room a larger limit needs. */
    private static final long PER_PHOTO = 1_500_000L;
    static final long MAX_BYTES = 40L << 20;
    private static final int TW = 320, TH = 180;
    private static final Object LOCK = new Object();
    /**
     * The index as last read or written, with its file and that file's time, held under LOCK:
     * Settings asks for it on every OK. Every reader gets this same array, so none changes it.
     */
    private static JSONArray cached;
    private static File cachedFile;
    private static long cachedAt;
    private static final Random RND = new Random();

    private Mine() { }

    static final class Unsupported extends IOException {
        Unsupported(String why) {
            super(why);
        }
    }

    /** The TV holds as many as it's set to keep: nothing is thrown out to make room. */
    static final class Full extends IOException {
        Full(String why) {
            super(why);
        }
    }

    /** How many photos this TV keeps, as set (shared by everyone on it). */
    static int keep(Context c) {
        return Prefs.device(c).getInt(KEEP_KEY, KEEP);
    }

    static void setKeep(Context c, int n) {
        Prefs.device(c).edit().putInt(KEEP_KEY, n).apply();
    }

    /** The largest limit the TV's free storage has room for (never less than the smallest choice). */
    static int keepCeiling(Context c) {
        long free;
        try {
            free = new android.os.StatFs(c.getFilesDir().getPath()).getAvailableBytes() + used(c);
        } catch (RuntimeException e) {
            return KEEP_CHOICES[KEEP_CHOICES.length - 1];
        }
        int ceiling = KEEP;
        // keep a few hundred megabytes for everything else the TV does
        for (int n : KEEP_CHOICES) if (free - 300L * (1 << 20) >= n * PER_PHOTO) ceiling = n;
        return ceiling;
    }

    /** What the stored photos take up now. */
    private static long used(Context c) {
        long total = 0;
        File[] files = dir(c).listFiles();
        for (int i = 0; files != null && i < files.length; i++) total += files[i].length();
        return total;
    }

    /**
     * How large a stored photo is: 2560x1440 where Aura's windows are drawn at QHD/4K (non-low-end),
     * 1920x1080 at 1080p, and a smaller 1536x864 copy on low-end or 720p TVs where memory is short.
     */
    private static int[] size(Context c) {
        if (!Perf.lowEnd(c) && Perf.uiAbove1080p(c)) return new int[]{2560, 1440};
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int w = Math.max(dm.widthPixels, dm.heightPixels);
        if (Perf.lowEnd(c) || w < 1920) return new int[]{1536, 864};
        return new int[]{1920, 1080};
    }

    // ---- reading -----------------------------------------------------------------------------

    /** Changes whenever a photo is added or removed, so readers can tell when to look again. */
    static long stamp(Context c) {
        return new File(dir(c), INDEX).lastModified();
    }

    /** Newest first, skipping any whose file has gone. */
    static List<Backdrop.Wallpaper> walls(Context c) {
        List<Backdrop.Wallpaper> out = new ArrayList<>();
        JSONArray index = readIndex(c);
        for (int i = 0; i < index.length(); i++) {
            JSONObject o = index.optJSONObject(i);
            if (o != null && new File(o.optString("path")).isFile()) out.add(new Backdrop.Wallpaper(o));
        }
        return out;
    }

    static int count(Context c) {
        return readIndex(c).length();
    }

    /** What the phone's page lists: id, title and whether it moves. */
    static JSONArray list(Context c) {
        JSONArray index = readIndex(c), out = new JSONArray();
        for (int i = 0; i < index.length(); i++) {
            JSONObject o = index.optJSONObject(i);
            if (o == null) continue;
            try {
                out.put(new JSONObject().put("id", o.optString("id")).put("title", o.optString("place")).put("gif", o.optBoolean("gif")));
            } catch (JSONException ignored) {
            }
        }
        return out;
    }

    static File thumb(Context c, String id) {
        return new File(dir(c), safe(id) + "_t.jpg");
    }

    /**
     * A thumbnail at the size Settings shows it (a 50×28 dp row picture): half the stored size, in
     * 16-bit colour, an eighth of the memory. Null when it can't be read.
     */
    static Bitmap smallThumb(Context c, String id) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = 2;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        try {
            return BitmapFactory.decodeFile(thumb(c, id).getPath(), o);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    /** Where an upload is written while it arrives. */
    static File part(Context c) {
        File d = dir(c);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return new File(d, Long.toString(System.currentTimeMillis(), 36) + RND.nextInt(1000) + ".part");
    }

    // ---- adding (on the server's thread) -----------------------------------------------------

    /**
     * Files a received upload: a GIF as it is, anything else re-encoded for the TV. Returns its
     * index entry; throws {@link Unsupported} when it isn't a picture Android can read.
     */
    static JSONObject add(Context c, File part, String name, String title) throws IOException {
        try {
            // the limit is checked first, before a minute's work on a photo that can't stay
            int keep = keep(c);
            if (count(c) >= keep) throw new Full(c.getString(R.string.the_tv_keeps_n_remove_some, keep));
            String id = Long.toString(System.currentTimeMillis(), 36) + Integer.toString(RND.nextInt(1296), 36);
            boolean gif = isGif(part);
            int[] wh = size(c);
            File out = new File(dir(c), id + (gif ? ".gif" : ".jpg"));
            File thFile = thumb(c, id);
            boolean committed = false;
            int accentColor;
            Bitmap still = null, rotated = null, shown = null, th = null, sample = null;
            try {
                try {
                    still = decode(part, wh[0], wh[1]);
                    // an iPhone's HEIC photo: Android reads those from 9 on; before that, say what to change
                    if (still == null) throw new Unsupported(c.getString(isHeif(part) ? R.string.heic_needs_android_9 : R.string.not_a_photo_the_tv_can_read));
                    rotated = gif ? still : rotate(still, orientation(part));
                    if (rotated != still) {
                        still.recycle();
                    }
                    still = null;
                    shown = gif ? rotated : compose(rotated, wh[0], wh[1]);
                    if (shown == null) throw new IOException("not enough memory");
                    if (shown != rotated) {
                        rotated.recycle();
                    }
                    rotated = null;
                    if (gif) {
                        if (!part.renameTo(out)) throw new IOException("couldn't keep the GIF");
                    } else {
                        save(shown, out, 90);
                    }
                    th = cover(shown, TW, TH);
                    save(th, thFile, 82);
                    th.recycle();
                    th = null;
                    sample = cover(shown, 96, 54);
                    accentColor = AppRepo.colorOf(new BitmapDrawable(c.getResources(), sample)) & 0xFFFFFF;
                    sample.recycle();
                    sample = null;
                    shown.recycle();
                    shown = null;
                } catch (OutOfMemoryError e) {
                    Trouble.caught("photo (upload memory)", e);
                    throw new IOException("not enough memory", e);
                } finally {
                    if (sample != null && !sample.isRecycled()) sample.recycle();
                    if (th != null && !th.isRecycled()) th.recycle();
                    if (shown != null && !shown.isRecycled()) shown.recycle();
                    if (rotated != null && !rotated.isRecycled()) rotated.recycle();
                    if (still != null && !still.isRecycled()) still.recycle();
                }
                JSONObject e = new JSONObject();
                e.put("id", id);
                e.put("kind", "mine");
                e.put("gif", gif);
                e.put("file", out.getName());
                e.put("path", out.getAbsolutePath());
                e.put("day", Daily.today());
                e.put("added", System.currentTimeMillis());
                e.put("place", headline(title, name));
                e.put("region", c.getString(gif ? R.string.your_gif : R.string.your_photo) + " · " + Words.date("d MMMM", System.currentTimeMillis()));
                e.put("line", "");
                e.put("mood", "day");
                e.put("accent", String.format(Locale.ROOT, "#%06X", accentColor));
                synchronized (LOCK) {
                    JSONArray index = readIndex(c), next = new JSONArray().put(e);
                    // two uploads arriving together: the second finds no room after all
                    if (index.length() >= keep) {
                        forget(c, e);
                        throw new Full(c.getString(R.string.the_tv_keeps_n_remove_some, keep));
                    }
                    for (int i = 0; i < index.length(); i++) {
                        JSONObject item = index.optJSONObject(i);
                        if (item != null) next.put(item);
                    }
                    write(c, next);
                    committed = true;
                }
                return e;
            } finally {
                if (!committed) {
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                    //noinspection ResultOfMethodCallIgnored
                    thFile.delete();
                }
            }
        } catch (JSONException e) {
            throw new IOException(e);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    static boolean remove(Context c, String id) {
        synchronized (LOCK) {
            JSONArray index = readIndex(c), next = new JSONArray();
            boolean found = false;
            for (int i = 0; i < index.length(); i++) {
                JSONObject o = index.optJSONObject(i);
                if (o == null) continue;
                if (o.optString("id").equals(id)) {
                    forget(c, o);
                    found = true;
                } else {
                    next.put(o);
                }
            }
            try {
                if (found) write(c, next);
            } catch (IOException e) {
                return false;
            }
            return found;
        }
    }

    static void clear(Context c) {
        synchronized (LOCK) {
            JSONArray index = readIndex(c);
            for (int i = 0; i < index.length(); i++) forget(c, index.optJSONObject(i));
            try {
                write(c, new JSONArray());
            } catch (IOException ignored) {
            }
        }
    }

    private static void forget(Context c, JSONObject o) {
        if (o == null) return;
        //noinspection ResultOfMethodCallIgnored
        new File(o.optString("path")).delete();
        //noinspection ResultOfMethodCallIgnored
        thumb(c, o.optString("id")).delete();
    }

    /** The title typed on the phone; else the file's name, unless that's a camera's name for it. */
    private static String headline(String title, String name) {
        String t = title == null ? "" : title.trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) {
            t = Daily.place(name == null ? "" : name, "");
            if (t.matches("(?i).*\\b(IMG|DSC|DCIM|PXL|DJI|MVIMG|image|photo|screenshot|whatsapp|download|giphy|tenor)\\b.*")
                    || t.matches(".*\\d{4,}.*") || t.length() < 2) t = "";
        }
        if (t.length() > 40) t = t.substring(0, t.lastIndexOf(' ', 40) > 20 ? t.lastIndexOf(' ', 40) : 40).trim();
        return t.isEmpty() ? Words.get(R.string.from_your_phone) : t;
    }

    // ---- pictures ----------------------------------------------------------------------------

    private static boolean isGif(File f) throws IOException {
        byte[] head = new byte[4];
        try (InputStream in = new FileInputStream(f)) {
            return in.read(head) == 4 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F' && head[3] == '8';
        }
    }

    /** HEIC or HEIF, as an iPhone takes them by default: its file says "ftyp" then the brand. */
    private static boolean isHeif(File f) throws IOException {
        byte[] head = new byte[12];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(head) != 12 || head[4] != 'f' || head[5] != 't' || head[6] != 'y' || head[7] != 'p') return false;
        }
        String brand = new String(head, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
        return brand.startsWith("hei") || brand.startsWith("hev") || brand.equals("mif1") || brand.equals("msf1");
    }

    /** Sample power-of-two factor capping extreme panoramas and huge photos to a safe pixel budget. */
    static int sampleFor(int outW, int outH, int W, int H) {
        int lo = Math.min(outW, outH), hi = Math.max(outW, outH), sample = 1;
        long maxPixels = Math.max(4_000_000L, (long) W * H * 2L);
        int maxDim = Math.max(4096, Math.max(W, H) * 2);
        while (hi / (sample * 2) >= W && lo / (sample * 2) >= H) sample *= 2;
        while (((long) (outW / sample) * (outH / sample) > maxPixels || hi / sample > maxDim)
                && (outW / (sample * 2) >= 1 && outH / (sample * 2) >= 1)) {
            sample *= 2;
        }
        return sample;
    }

    /** Decoded no larger than it needs to be to fill the TV (a GIF gives its first frame). */
    private static Bitmap decode(File f, int W, int H) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sampleFor(o.outWidth, o.outHeight, W, H);
        try {
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (OutOfMemoryError e) {
            throw new IOException("not enough memory", e);
        }
    }

    private static int orientation(File f) {
        try {
            return new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException | RuntimeException e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /** As {@link #orientation(File)}, of a photo still in memory; upright before Android 7, which reads Exif from files only. */
    static int orientation(byte[] data) {
        if (android.os.Build.VERSION.SDK_INT < 24) return ExifInterface.ORIENTATION_NORMAL;
        try {
            return new ExifInterface(new java.io.ByteArrayInputStream(data)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException | RuntimeException e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    /** {@code b} turned the way its camera said it was held ({@code orientation}, an Exif value); {@code b} itself when it's upright. */
    static Bitmap rotate(Bitmap b, int orientation) {
        if (b == null) return null;
        int deg = orientation == ExifInterface.ORIENTATION_ROTATE_90 ? 90
                : orientation == ExifInterface.ORIENTATION_ROTATE_180 ? 180
                : orientation == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
        if (deg == 0) return b;
        Matrix m = new Matrix();
        m.setRotate(deg);
        try {
            return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        } catch (OutOfMemoryError e) {
            return b;
        }
    }

    /**
     * Wide shots fill the screen. Anything taller sits whole, with rounded corners and a soft
     * shadow, on a blurred and dimmed copy of itself, the way photos are framed on Apple TV.
     */
    private static Bitmap compose(Bitmap b, int W, int H) {
        Bitmap out = null, cov = null, bg = null;
        try {
            float aspect = b.getWidth() / (float) b.getHeight();
            if (aspect >= 1.45f) return cover(b, W, H);
            out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            cov = cover(b, 384, 216);
            bg = Backdrop.blur(cov);
            if (cov != bg) {
                cov.recycle();
                cov = null;
            }
            p.setColorFilter(new LightingColorFilter(0x7A7A7A, 0));
            Matrix m = new Matrix();
            m.setScale(W / (float) bg.getWidth(), H / (float) bg.getHeight());
            cv.drawBitmap(bg, m, p);
            bg.recycle();
            bg = null;
            p.setColorFilter(null);

            // small enough that the backdrop's slow zoom never crops it
            float fh = H * 0.8f, fw = fh * aspect;
            if (fw > W * 0.86f) {
                fw = W * 0.86f;
                fh = fw / aspect;
            }
            RectF r = new RectF((W - fw) / 2f, (H - fh) / 2f, (W + fw) / 2f, (H + fh) / 2f);
            float radius = 22f;
            Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadow.setColor(0x73000000);
            shadow.setMaskFilter(new BlurMaskFilter(36f, BlurMaskFilter.Blur.NORMAL));
            cv.drawRoundRect(r.left, r.top + 14f, r.right, r.bottom + 14f, radius, radius, shadow);
            BitmapShader sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix sm = new Matrix();
            sm.setScale(fw / b.getWidth(), fh / b.getHeight());
            sm.postTranslate(r.left, r.top);
            sh.setLocalMatrix(sm);
            p.setShader(sh);
            cv.drawRoundRect(r, radius, radius, p);
            return out;
        } catch (OutOfMemoryError e) {
            if (bg != null && !bg.isRecycled()) bg.recycle();
            if (cov != null && !cov.isRecycled()) cov.recycle();
            if (out != null && !out.isRecycled()) out.recycle();
            return null;
        }
    }

    private static Bitmap cover(Bitmap b, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        float s = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((w - b.getWidth() * s) / 2f, (h - b.getHeight() * s) / 2f);
        new Canvas(out).drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    private static void save(Bitmap b, File f, int quality) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, quality, fo)) throw new IOException("couldn't save");
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("couldn't save");
        }
    }

    // ---- index ---------------------------------------------------------------------------------

    private static String safe(String id) {
        return id.replaceAll("[^a-z0-9]", "");
    }

    private static File dir(Context c) {
        return new File(c.getFilesDir(), DIR);
    }

    private static JSONArray readIndex(Context c) {
        File f = new File(dir(c), INDEX);
        synchronized (LOCK) {
            long at = f.lastModified();
            if (f.equals(cachedFile) && at == cachedAt) return cached;
            JSONArray index = new JSONArray();
            if (f.isFile()) {
                try (InputStream in = new FileInputStream(f)) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
                    index = new JSONArray(new String(bo.toByteArray(), StandardCharsets.UTF_8));
                } catch (IOException | JSONException e) {
                    return new JSONArray();
                }
            }
            cached = index;
            cachedFile = f;
            cachedAt = at;
            return index;
        }
    }

    private static void write(Context c, JSONArray index) throws IOException {
        File d = dir(c);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        File f = new File(d, INDEX), tmp = new File(d, INDEX + ".tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(index.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("couldn't write the index");
        synchronized (LOCK) {
            cached = index;
            cachedFile = f;
            cachedAt = f.lastModified();
        }
    }
}

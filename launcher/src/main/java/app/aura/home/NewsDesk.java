package app.aura.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * The News widget's running order: which story is on now, its photograph ready before it's shown,
 * and the reading of newer ones. Main thread only; files, pictures and the network are off it.
 */
final class NewsDesk {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Compat.background("news-files", android.os.Process.THREAD_PRIORITY_BACKGROUND),
            net = Compat.background("news", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    /** The story on show changed, or what's known of it. */
    private final Runnable changed;

    private List<News.Story> stories = Collections.emptyList();
    private String place = "", key = "";
    private int at;
    private Bitmap photo;
    /** Grows with each change of story or place, so a slow read never shows over a newer one. */
    private int turn;
    private boolean loaded, reading, moving, closed;
    /** The last look for news found none to be had: offline, most likely. */
    private boolean none;

    /** All of the country, not the widget's own place. */
    private final boolean whole;
    /** How wide its photographs are drawn, px. */
    private final int wide;

    NewsDesk(Context c, Runnable changed) {
        this(c, false, widest(), changed);
    }

    NewsDesk(Context c, boolean whole, int wide, Runnable changed) {
        this.whole = whole;
        this.wide = wide;
        app = c.getApplicationContext();
        this.changed = changed;
    }

    List<News.Story> stories() {
        return stories;
    }

    int at() {
        return at;
    }

    /** Looked, and found none: rather than still looking. */
    boolean none() {
        return none;
    }

    String place() {
        return place;
    }

    /** The widget's face now, at this size. */
    NewsTile face(int span) {
        if (stories.isEmpty()) {
            return new NewsTile(place, app.getString(none ? R.string.news_offline : R.string.news_loading), "", 0, 0, span, null);
        }
        News.Story s = stories.get(at);
        return new NewsTile(place, s.title, s.byline(), at, stories.size(), span, photo);
    }

    /** Looks for newer stories when those here are old, or are another place's. Cheap when there's nothing to do. */
    void check() {
        if (closed) return;
        // another profile, place or language since
        if (loaded && !key.equals(News.key(app, whole))) {
            none = false;
            stories = Collections.emptyList();
            photo = null;
            at = 0;
            place = News.name(app, whole);
            loaded = false;
            changed.run();
        }
        if (!loaded) load(false);
        if (reading) return;
        reading = true;
        net.execute(() -> {
            final boolean got = News.refresh(app, whole);
            final boolean empty = !got && News.stamp(app, whole) == 0;
            main.post(() -> {
                reading = false;
                if (closed) return;
                if (got) load(true);
                else if (empty && stories.isEmpty() && !none) {
                    none = true;
                    changed.run();
                }
            });
        });
    }

    /** What's kept on this TV. {@code newer}: a fresh reading, shown from its first story. */
    private void load(final boolean newer) {
        loaded = true;
        key = News.key(app, whole);
        final int mine = ++turn;
        moving = false;
        final String was = stories.isEmpty() ? "" : stories.get(at).url;
        files.execute(() -> {
            final String name = News.name(app, whole);
            final List<News.Story> all = News.load(app, whole);
            int first = 0;
            // the one being read stays on while a newer list comes in behind it
            if (!newer) for (int i = 0; i < all.size(); i++) if (!was.isEmpty() && was.equals(all.get(i).url)) first = i;
            final int start = first;
            final Bitmap b = all.isEmpty() ? null : decode(all.get(start).picture, wide);
            main.post(() -> {
                if (closed || mine != turn) return;
                place = name;
                stories = all;
                at = start;
                photo = b;
                if (!all.isEmpty()) none = false;
                changed.run();
            });
        });
    }

    /** The next story, or the one before; it's shown once its photograph is ready. */
    void move(int by) {
        if (closed || moving || stories.size() < 2 || by == 0) return;
        moving = true;
        final int mine = ++turn, to = ((at + by) % stories.size() + stories.size()) % stories.size();
        final String path = stories.get(to).picture;
        files.execute(() -> {
            final Bitmap b = decode(path, wide);
            main.post(() -> {
                if (closed || mine != turn) return;
                moving = false;
                at = to;
                photo = b;
                changed.run();
            });
        });
    }

    void close() {
        closed = true;
        files.shutdown();
        net.shutdown();
    }

    /** As wide as the large tile, so a photograph costs no more memory than it's drawn at. */
    private static int widest() {
        return Math.min(960, Ui.dp(Ui.light ? 240 : 400));
    }

    /** In memory a painter can draw from, about {@code width} wide; null without a picture. */
    static Bitmap decode(String path, int width) {
        if (path.isEmpty()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0) return null;
            o.inJustDecodeBounds = false;
            // decoded straight to the size asked for, not halved past it
            if (o.outWidth > width) {
                o.inScaled = true;
                o.inDensity = o.outWidth;
                o.inTargetDensity = width;
            }
            return BitmapFactory.decodeFile(path, o);
        } catch (OutOfMemoryError | RuntimeException e) {
            return null;
        }
    }
}

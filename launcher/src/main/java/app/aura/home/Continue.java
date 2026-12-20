package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.tv.TvContract;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import android.text.TextUtils;

/**
 * Continue Watching from Android TV's own Watch Next list, where apps put what you're partway
 * through. Read on demand (no service); needs the TV listings permission, granted at setup.
 */
final class Continue {
    static final class Item {
        String title, sub, kicker, pkg, desc;
        // Only populated for the text-first library. Never persisted.
        String posterUri, localArt, episode, decodedFrom;
        volatile Bitmap art;
        Intent intent;
        float progress;
        long leftMin;
        boolean nowPlaying, posterCard, appOnly;

        /** The same item (and the same picture), to change without changing anyone else's. */
        Item copy() {
            Item c = new Item();
            c.title = title;
            c.sub = sub;
            c.kicker = kicker;
            c.pkg = pkg;
            c.desc = desc;
            c.posterUri = posterUri;
            c.localArt = localArt;
            c.episode = episode;
            c.decodedFrom = decodedFrom;
            c.art = art;
            c.intent = intent != null ? new Intent(intent) : null;
            c.progress = progress;
            c.leftMin = leftMin;
            c.nowPlaying = nowPlaying;
            c.posterCard = posterCard;
            c.appOnly = appOnly;
            return c;
        }
    }

    /**
     * What TalkBack says for a card: "Partway through X, 20 minutes left" for something under way
     * (the time left when the app gave it), else its title.
     */
    static String spoken(Item it) {
        String title = it.title == null ? "" : it.title;
        if (it.progress <= 0f) return title;
        if (it.leftMin <= 0) return Words.get(R.string.partway_through, title);
        return Words.get(R.string.partway_through_left, title,
                Words.count(R.plurals.n_minutes, (int) Math.min(it.leftMin, Integer.MAX_VALUE)));
    }

    private static final String[] COLUMNS = {
            TvContract.WatchNextPrograms.COLUMN_TITLE,
            TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE,
            TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER,
            TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
            TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI,
            TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI,
            TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
            TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS,
            TvContract.WatchNextPrograms.COLUMN_INTENT_URI,
            TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME,
            TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION,
            TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
    };

    /** Rows an app hasn't touched in this long are something you've moved on from, not something to continue. */
    private static final long STALE_MS = 60L * 86_400_000L;

    private Continue() { }

    /**
     * Up to {@code max} unfinished items, most recently watched first, artwork loaded (wide
     * thumbnails preferred, for a cinematic card). Empty when none or no permission. Off the main thread.
     */
    static List<Item> all(Context c, int max) {
        // pressing Home again and again shouldn't ask the streaming apps each time: a minute's cache
        // one list for everyone asking (the stack wants 4, Top Shelf 8): asking for fewer never
        // throws the minute's cache away, and the artwork with it
        long now = android.os.SystemClock.elapsedRealtime();
        // the list is one profile's (a kids' profile is read without what it hides): another profile
        // switched to within the minute was shown the last one's
        String who = profileKey(c);
        List<Item> all;
        // one reading at a time: the stack and Top Shelf both ask the moment home comes back, and the
        // second waits for the first one's list instead of asking the TV's listings all over again.
        // CACHE_LOCK is held only for an instant, never across read(), so trim() and clearCache() on
        // the main thread never wait on a slow TV provider or picture download.
        synchronized (READING) {
            int gen;
            synchronized (CACHE_LOCK) {
                all = cached != null && max <= READ && now - cachedAt < 60_000 && who.equals(cachedFor) ? cached : null;
                gen = cacheGen;
            }
            if (all == null) {
                all = read(c, Math.max(READ, max));
                synchronized (CACHE_LOCK) {
                    if (gen == cacheGen) {
                        cached = all;
                        cachedAt = now;
                        cachedFor = who;
                    }
                }
            }
        }
        // copies: Top Shelf labels its own, and the stack mustn't see a card change under it
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < all.size() && i < max; i++) out.add(all.get(i).copy());
        return out;
    }

    /** Already-cached unfinished items without blocking on provider/network I/O, or null when uncached/stale. */
    static List<Item> cached(Context c, int max) {
        if (max <= 0) return new ArrayList<>();
        long now = android.os.SystemClock.elapsedRealtime();
        String who = profileKey(c);
        List<Item> hit;
        synchronized (CACHE_LOCK) {
            hit = cached != null && max <= READ && now - cachedAt < 60_000 && who.equals(cachedFor) ? cached : null;
        }
        if (hit == null) return null;
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < hit.size() && i < max; i++) out.add(hit.get(i).copy());
        return out;
    }

    /** As many as anything shows at once. */
    private static final int READ = 8;
    private static final Object READING = new Object();
    /** Guards the in-memory caches for nanoseconds only; never held across provider or network reads. */
    private static final Object CACHE_LOCK = new Object();
    private static int cacheGen;
    private static List<Item> cached;
    private static long cachedAt;
    /** Whose list {@link #cached} is: the profile and, for a kids' one, what it hid when read. */
    private static String cachedFor;

    /** Read afresh next time (the tests' listings change under it, or an app was just left). Never blocks on readers. */
    static void clearCache() {
        synchronized (CACHE_LOCK) {
            cacheGen++;
            cached = null;
            cachedFor = null;
            previewsCached.clear();
            previewsAt.clear();
            channelsCached = null;
            channelsId = null;
            channelsAt = 0;
        }
    }

    /** One-shot text-only listing for My Shows. Never waits on artwork or the artwork lock. */
    static List<Item> listings(Context c, int max) {
        return read(c, max, false);
    }

    private static List<Item> read(Context c, int max) {
        return read(c, max, true);
    }

    private static List<Item> read(Context c, int max, boolean art) {
        List<Item> out = new ArrayList<>();
        List<String> pictures = new ArrayList<>();
        // the Watch Next list arrived with Android 8
        if (android.os.Build.VERSION.SDK_INT < 26 || !Compat.granted(c, "android.permission.READ_TV_LISTINGS")) return out;
        List<Row> rows = new ArrayList<>();
        try (Cursor cur = shown(c, TvContract.WatchNextPrograms.CONTENT_URI, COLUMNS,
                TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS + " DESC")) {
            if (cur == null) return out;
            long now = System.currentTimeMillis();
            while (cur.moveToNext()) {
                if (removed(cur, COLUMNS.length)) continue;
                String intentUri = cur.getString(8);
                if (intentUri == null) continue;
                // a watchlist entry (saved for later, never started) isn't something to continue; nor
                // is a title the app last touched two months ago
                if (cur.getInt(11) == TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_WATCHLIST) continue;
                long touched = cur.isNull(12) ? 0 : engagedAt(cur.getLong(12));
                if (touched > 0 && now - touched > STALE_MS) continue;
                Item it = new Item();
                it.title = cur.getString(0);
                it.pkg = cur.getString(9);
                // a kids' profile doesn't see what it hides, not even its half-watched shows
                if (!HomeKeys.allowed(c, it.pkg)) continue;
                it.intent = parseTvIntent(c, intentUri, it.pkg);
                if (it.intent == null) continue;
                long pos = cur.getLong(6), dur = cur.getLong(7);
                if (dur > 0 && pos > 0 && pos / (float) dur > 0.95f) continue;
                it.progress = progressOf(pos, dur);
                it.desc = cleanDesc(it.title, cur.getString(10));
                it.sub = subline(it, cur.getString(2), cur.getString(3), cur.getString(1), pos, dur, null, null);
                if (!art) {
                    it.posterUri = cur.getString(4);
                    if (it.posterUri == null || it.posterUri.isEmpty()) it.posterUri = cur.getString(5);
                    it.episode = cur.getString(1);
                }
                rows.add(new Row(it, cur.getString(5) != null ? cur.getString(5) : cur.getString(4), touched));
            }
        } catch (Exception ignored) {
            // a provider that misbehaves never takes For You down with it
        }
        // newest first by when each was really watched: the listing's own order puts a time written
        // in seconds behind every other
        Collections.sort(rows, (a, b) -> Long.compare(b.touched, a.touched));
        java.util.Set<String> titles = new java.util.HashSet<>();
        for (Row r : rows) {
            if (out.size() >= max) break;
            // an app listing the same show twice (to continue, and its next episode): the newer one
            if (!titles.add(r.item.pkg + "/" + key(r.item.title))) continue;
            out.add(r.item);
            if (art) r.item.decodedFrom = r.picture;
            pictures.add(r.picture);
        }
        if (art) loadAll(c, out, pictures);
        return out;
    }

    /** A row of the listing, kept until the whole list is read and put in order. */
    private static final class Row {
        final Item item;
        final String picture;
        final long touched;

        Row(Item item, String picture, long touched) {
            this.item = item;
            this.picture = picture;
            this.touched = touched;
        }
    }

    /**
     * When an app last touched a row, in milliseconds. A few apps write seconds into that column,
     * which would read as a day in 1970 and drop the row as long forgotten.
     */
    static long engagedAt(long raw) {
        return raw > 0 && raw < 10_000_000_000L ? raw * 1000 : raw;
    }

    /** Shared bounded pool for fetching Continue / Top Shelf artwork at background priority. */
    private static final java.util.concurrent.ExecutorService ART_POOL;

    static {
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(
                3, 3, 30L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                r -> new SafeThread(() -> {
                    // behind the screen: these used to compete with every frame, worst just after a restart
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    r.run();
                }, "continue-art"),
                new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
        pool.allowCoreThreadTimeOut(true);
        ART_POOL = pool;
    }

    /**
     * Each item's picture, fetched side by side rather than one after another: bounded to three
     * background workers so slow servers never spawn unbounded threads.
     */
    private static void loadAll(Context c, List<Item> items, List<String> uris) {
        List<java.util.concurrent.Future<?>> tasks = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            final Item it = items.get(i);
            final String uri = uris.get(i);
            if (uri == null) continue;
            tasks.add(ART_POOL.submit(() -> it.art = load(c, uri)));
        }
        long until = android.os.SystemClock.elapsedRealtime() + 12_000;
        for (java.util.concurrent.Future<?> f : tasks) {
            try {
                f.get(Math.max(1, until - android.os.SystemClock.elapsedRealtime()), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (java.util.concurrent.TimeoutException e) {
                f.cancel(false);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException ignored) {
            }
        }
    }

    /** The last few apps rested on, with their pictures: more would hold tens of megabytes of posters. */
    private static final int PREVIEWS_KEPT = 3;
    private static final java.util.LinkedHashMap<String, List<Item>> previewsCached = new java.util.LinkedHashMap<>(8, 0.75f, true);
    private static final Map<String, Long> previewsAt = new HashMap<>();

    /**
     * What {@code pkg} offers on its own Android TV home-screen rows (preview channels), newest
     * first, for Top Shelf. Some TVs only let their own launcher read these: then this is empty.
     * YouTube Music and TizenTube share YouTube's preview rows when they publish none of their own.
     */
    static List<Item> previews(Context c, String pkg, int max) {
        List<Item> out = new ArrayList<>();
        if (pkg == null || max <= 0 || !HomeKeys.allowed(c, pkg)
                || android.os.Build.VERSION.SDK_INT < 26 || !Compat.granted(c, "android.permission.READ_TV_LISTINGS")) return out;
        String cacheKey = profileKey(c) + "|" + pkg;
        long now = android.os.SystemClock.elapsedRealtime();
        int gen;
        synchronized (CACHE_LOCK) {
            List<Item> hit = previewsCached.get(cacheKey);
            Long at = previewsAt.get(cacheKey);
            if (hit != null && at != null && now - at < 60_000 && (max <= READ || hit.size() >= max)) {
                for (int i = 0; i < hit.size() && i < max; i++) out.add(hit.get(i).copy());
                return out;
            }
            gen = cacheGen;
        }
        boolean ytMusic = "com.google.android.youtube.tvmusic".equals(pkg);
        boolean ytClient = PlayerApps.isYoutube(pkg) && !"com.google.android.youtube.tv".equals(pkg);
        java.util.Set<Long> musicChannels = ytMusic ? youtubeMusicChannels(c) : Collections.emptySet();
        String[] cols = {TvContract.PreviewPrograms.COLUMN_TITLE, TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
                TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI,
                TvContract.PreviewPrograms.COLUMN_INTENT_URI, TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME,
                TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS,
                TvContract.PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER, TvContract.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
                TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, TvContract.PreviewPrograms.COLUMN_AUTHOR};
        List<Item> raw = new ArrayList<>(), fallback = new ArrayList<>();
        List<String> uris = new ArrayList<>(), fallbackUris = new ArrayList<>();
        // no selection: Android's TV provider refuses one from any app but its own system ones, and
        // already narrows the rows to those an app with the listings permission may read. It does
        // take a package to read one app's rows only; YouTube's clients also show YouTube's rows
        Uri uri = ytMusic || ytClient ? TvContract.PreviewPrograms.CONTENT_URI
                : TvContract.PreviewPrograms.CONTENT_URI.buildUpon().appendQueryParameter("package", pkg).build();
        try (Cursor cur = previewCursor(c, uri, cols)) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                if (removed(cur, cols.length)) continue;
                String rowPkg = cur.getString(5);
                boolean direct = pkg.equals(rowPkg);
                boolean fromYt = (ytMusic || ytClient) && "com.google.android.youtube.tv".equals(rowPkg);
                if ((!direct && !fromYt) || !HomeKeys.allowed(c, rowPkg)) continue;
                String intentUri = cur.getString(4), title = cur.getString(0);
                String art = cur.getString(3);
                if (android.text.TextUtils.isEmpty(art)) art = cur.getString(2);
                long pos = cur.getLong(6), dur = cur.getLong(7);
                float progress = progressOf(pos, dur);
                if (intentUri == null || title == null || (art == null && progress <= 0f)) continue;
                long channelId = cur.getLong(10);
                String desc = cur.getString(1), author = cur.getString(11);
                boolean musicRow = direct || (ytMusic && (musicChannels.contains(channelId) || looksLikeMusic(title, desc, author)));
                Item it = new Item();
                it.title = title;
                it.pkg = pkg;
                it.desc = cleanDesc(title, desc);
                it.intent = parseTvIntent(c, intentUri, rowPkg);
                if (it.intent == null) continue;
                if (ytClient && !direct) {
                    // open YouTube's preview video inside TizenTube / SmartTube
                    it.intent = retargetYoutube(c, it.intent, pkg);
                    if (it.intent == null) continue;
                }
                it.progress = progress;
                it.sub = subline(it, cur.getString(8), cur.getString(9), null, pos, dur, desc, author);
                if (direct || musicRow) {
                    raw.add(it);
                    uris.add(art);
                } else {
                    fallback.add(it);
                    fallbackUris.add(art);
                }
            }
        } catch (Exception ignored) {
            // not readable here, or a misbehaving provider: Top Shelf falls back to Watch Next
        }
        if (raw.size() < max && !fallback.isEmpty()) {
            raw.addAll(fallback);
            uris.addAll(fallbackUris);
        }
        // anything partway through in this app's channel rises to the front so you can resume it at once
        List<Item> candidates = new ArrayList<>();
        List<String> candidateUris = new ArrayList<>();
        java.util.Set<String> seenTitles = new java.util.HashSet<>();
        int want = Math.max(READ, max) + 2;
        for (int pass = 0; pass < 2 && candidates.size() < want; pass++) {
            for (int i = 0; i < raw.size() && candidates.size() < want; i++) {
                Item it = raw.get(i);
                if ((pass == 0) != (it.progress > 0f)) continue;
                if (!seenTitles.add(key(it.title))) continue;
                candidates.add(it);
                candidateUris.add(uris.get(i));
            }
        }
        loadAll(c, candidates, candidateUris);
        List<Item> kept = new ArrayList<>();
        boolean missed = false;
        for (Item it : candidates) {
            if (it.art == null && it.progress <= 0f) missed = true;
            else if (kept.size() < Math.max(READ, max)) kept.add(it);
        }
        synchronized (CACHE_LOCK) {
            if (gen == cacheGen) {
                previewsCached.put(cacheKey, kept);
                // a picture that didn't come (a slow network, a TV short of memory) is asked for again
                // in ten seconds, not a minute: Prime Video's cards stayed away while its posters were late
                previewsAt.put(cacheKey, missed ? now - 50_000 : now);
                java.util.Iterator<String> old = previewsCached.keySet().iterator();
                while (previewsCached.size() > PREVIEWS_KEPT && old.hasNext()) {
                    previewsAt.remove(old.next());
                    old.remove();
                }
            }
        }
        for (int i = 0; i < kept.size() && i < max; i++) out.add(kept.get(i).copy());
        return out;
    }

    /**
     * Asks apps to put their rows on the TV's home screen ({@code only}, or every app that listens).
     * Google TV's own home sends this when an app arrives; switched off, nothing does, and apps that
     * wait for it never publish rows Top Shelf can read. (SonyLIV ignores it: it only feeds Google's
     * Engage.) It isn't a protected broadcast: any app may send it, one app at a time by name. Off
     * the main thread.
     */
    static void askToPublish(Context c, String only) {
        if (android.os.Build.VERSION.SDK_INT < 26) return;
        Intent ask = new Intent(TvContract.ACTION_INITIALIZE_PROGRAMS);
        if (only != null) ask.setPackage(only);
        List<android.content.pm.ResolveInfo> apps;
        try {
            apps = c.getPackageManager().queryBroadcastReceivers(ask, 0);
        } catch (RuntimeException e) {
            return;
        }
        for (android.content.pm.ResolveInfo r : apps) {
            if (r.activityInfo == null || c.getPackageName().equals(r.activityInfo.packageName)) continue;
            try {
                c.sendBroadcast(new Intent(TvContract.ACTION_INITIALIZE_PROGRAMS)
                        .setClassName(r.activityInfo.packageName, r.activityInfo.name));
            } catch (RuntimeException e) {
                // a TV that keeps it for the system after all: noted once, nobody else asked
                Trouble.caught("asking apps for their rows", e);
                return;
            }
        }
    }

    /** Channel IDs published by YouTube whose title is Music (e.g. "Music", "YouTube Music"). */
    private static java.util.Set<Long> youtubeMusicChannels(Context c) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        String[] cols = {TvContract.Channels._ID, TvContract.Channels.COLUMN_PACKAGE_NAME, TvContract.Channels.COLUMN_DISPLAY_NAME};
        try (Cursor cur = c.getContentResolver().query(TvContract.Channels.CONTENT_URI, cols, null, null, null)) {
            if (cur == null) return ids;
            while (cur.moveToNext()) {
                String pkg = cur.getString(1), name = cur.getString(2);
                if ("com.google.android.youtube.tv".equals(pkg) && name != null
                        && name.toLowerCase(Locale.ROOT).contains("music")) {
                    ids.add(cur.getLong(0));
                }
            }
        } catch (Exception ignored) {
        }
        return ids;
    }

    private static boolean looksLikeMusic(String title, String desc, String author) {
        String s = ((title != null ? title : "") + " " + (desc != null ? desc : "") + " " + (author != null ? author : ""))
                .toLowerCase(Locale.ROOT);
        return s.contains("official music video") || s.contains("official video") || s.contains("official audio")
                || s.contains("lyric") || s.contains("vevo") || s.contains(" - topic") || s.contains("album")
                || s.contains("remix") || s.contains("feat.") || s.contains("ft.");
    }

    /**
     * Your own picks from apps that keep them on their Android TV channel rather than in Watch Next:
     * Netflix, for one, puts what you're partway through and what it picked for your profile there.
     * For each of {@code apps} (most used first): something partway through, else the top of its row;
     * one each, up to {@code max}, leaving out titles in {@code skip} (normalised, see {@link #key}).
     * Pictures are fetched only for those kept. Off the main thread; kept a minute, like Watch Next.
     */
    static List<Item> channels(Context c, List<String> apps, Set<String> skip, int max) {
        if (apps == null || apps.isEmpty() || max <= 0) return Collections.emptyList();
        if (skip == null) skip = Collections.emptySet();
        long now = android.os.SystemClock.elapsedRealtime();
        String id = profileKey(c) + "|" + apps.hashCode() + "|" + skip.hashCode() + "|" + max;
        List<Item> all;
        synchronized (CHANNELS_LOCK) {
            int gen;
            synchronized (CACHE_LOCK) {
                all = channelsCached != null && id.equals(channelsId) && now - channelsAt < 60_000 ? channelsCached : null;
                gen = cacheGen;
            }
            if (all == null) {
                all = readChannels(c, apps, skip, max);
                synchronized (CACHE_LOCK) {
                    if (gen == cacheGen) {
                        channelsCached = all;
                        channelsId = id;
                        channelsAt = now;
                    }
                }
            }
        }
        List<Item> out = new ArrayList<>(all.size());
        for (int i = 0; i < all.size() && i < max; i++) out.add(all.get(i).copy());
        return out;
    }

    private static final Object CHANNELS_LOCK = new Object();
    private static List<Item> channelsCached;
    private static String channelsId;
    private static long channelsAt;

    private static List<Item> readChannels(Context c, List<String> apps, Set<String> skip, int max) {
        List<Item> out = new ArrayList<>();
        if (max <= 0 || apps.isEmpty() || android.os.Build.VERSION.SDK_INT < 26
                || !Compat.granted(c, "android.permission.READ_TV_LISTINGS")) return out;
        String[] cols = {TvContract.PreviewPrograms.COLUMN_TITLE, TvContract.PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER,
                TvContract.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
                TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI,
                TvContract.PreviewPrograms.COLUMN_INTENT_URI, TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME,
                TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS,
                TvContract.PreviewPrograms.COLUMN_CHANNEL_ID};
        // which of each app's rows are yours (continue watching, your list) and which are its shop window
        Map<Long, Integer> rowRank = rowRanks(c);
        Map<String, Integer> bestRank = new HashMap<>();
        Map<String, Item> best = new HashMap<>();
        Map<String, String> pictures = new HashMap<>();
        // no selection (see previews); the rows come in each app's own order, its first pick first
        try (Cursor cur = shown(c, TvContract.PreviewPrograms.CONTENT_URI, cols,
                TvContract.PreviewPrograms.COLUMN_WEIGHT + " DESC")) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                if (removed(cur, cols.length)) continue;
                String title = cur.getString(0), intentUri = cur.getString(6), pkg = cur.getString(7);
                String picture = cur.getString(5) != null ? cur.getString(5) : cur.getString(4);
                long pos = cur.getLong(8), dur = cur.getLong(9);
                float progress = progressOf(pos, dur);
                if (title == null || intentUri == null || pkg == null || (picture == null && progress <= 0f)
                        || !apps.contains(pkg) || !HomeKeys.allowed(c, pkg) || skip.contains(key(title))) continue;
                Integer r = rowRank.get(cur.getLong(10));
                int rank = r != null ? r : 0;
                Item had = best.get(pkg);
                // an app's first pick from its most personal row; something partway through beats all
                if (had != null) {
                    boolean partway = progress > 0f;
                    if (had.progress > 0f || !partway && rank <= bestRank.get(pkg)) continue;
                }
                Item it = new Item();
                it.intent = parseTvIntent(c, intentUri, pkg);
                if (it.intent == null) continue;
                it.title = title;
                it.pkg = pkg;
                it.progress = progress;
                String shortDesc = cur.getString(3);
                it.desc = cleanDesc(title, shortDesc);
                it.sub = subline(it, cur.getString(1), cur.getString(2), null, pos, dur, shortDesc, null);
                // what the row is called says what it is, even when the app leaves out the progress
                if (it.progress <= 0f) it.kicker = rank == 3 ? Words.get(R.string.continue_watching_caps) : rank == 2 ? Words.get(R.string.on_your_list) : null;
                best.put(pkg, it);
                bestRank.put(pkg, rank);
                pictures.put(pkg, picture);
            }
        } catch (Exception ignored) {
            // not readable on this TV, or a misbehaving provider: the stack goes on without them
        }
        // something you're partway through first, then by how much you use the app (a stable sort)
        List<String> order = new ArrayList<>();
        for (String pkg : apps) if (best.containsKey(pkg)) order.add(pkg);
        Collections.sort(order, (a, b) -> Boolean.compare(best.get(b).progress > 0f, best.get(a).progress > 0f));
        // a few spare in case a picture won't load, all fetched at once
        List<Item> tried = new ArrayList<>();
        List<String> uris = new ArrayList<>();
        for (int i = 0; i < order.size() && i < max + 2; i++) {
            tried.add(best.get(order.get(i)));
            uris.add(pictures.get(order.get(i)));
        }
        loadAll(c, tried, uris);
        java.util.Set<String> seenTitles = new java.util.HashSet<>();
        for (Item it : tried) if ((it.art != null || it.progress > 0f) && seenTitles.add(key(it.title)) && out.size() < max) out.add(it);
        return out;
    }

    /**
     * How personal each app row is, by its name: 3 for what you're partway through ("Continue
     * watching", "Resume"), 2 for your own list ("My List", "Watchlist", "Subscriptions"), 1 for
     * picks made for you ("Top picks for you", "Recommended"), 0 for an app's shop window
     * ("Trending now", "New releases"). The rows of every app that lets them be searched can be
     * read, with their names; an app's first row used to win, whatever it was.
     */
    private static Map<Long, Integer> rowRanks(Context c) {
        Map<Long, Integer> out = new HashMap<>();
        String[] cols = {TvContract.Channels._ID, TvContract.Channels.COLUMN_DISPLAY_NAME};
        try (Cursor cur = c.getContentResolver().query(TvContract.Channels.CONTENT_URI, cols, null, null, null)) {
            if (cur == null) return out;
            while (cur.moveToNext()) {
                String name = cur.getString(1);
                if (name == null) continue;
                out.put(cur.getLong(0), rank(name));
            }
        } catch (Exception ignored) {
            // no names here: every row counts the same, as before
        }
        return out;
    }

    static int rank(String rowName) {
        String n = rowName.toLowerCase(Locale.ROOT);
        if (n.contains("continue") || n.contains("resume") || n.contains("keep watching") || n.contains("watch next")
                || n.contains("in progress") || n.contains("next up") || n.contains("on deck")) return 3;
        if (n.contains("my list") || n.contains("watchlist") || n.contains("watch list") || n.contains("subscription")
                || n.contains("saved") || n.contains("favourite") || n.contains("favorite") || n.contains("library")
                || n.contains("watch history") || n.contains("viewing history")) return 2;
        if (n.contains("for you") || n.contains("top picks") || n.contains("recommended") || n.contains("because you")
                || n.contains("picked for") || n.contains("your ")) return 1;
        return 0;
    }

    private static final int GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;

    /**
     * Parses a TvProvider {@code COLUMN_INTENT_URI} or persisted card intent safely: strips selectors,
     * ClipData and URI grant flags, blocks Aura's own internal activities and hidden kids-profile apps,
     * and scopes bare URIs (like {@code vlclauncher://} or {@code https://www.hotstar.com/...}) to
     * {@code rowPkg} so Android opens the owning app directly rather than a browser or chooser.
     */
    static Intent parseTvIntent(Context c, String intentUri, String rowPkg) {
        if (c == null || intentUri == null) return null;
        String raw = intentUri.trim();
        if (raw.isEmpty()) return null;
        Intent i;
        try {
            i = Intent.parseUri(raw, Intent.URI_INTENT_SCHEME);
        } catch (java.net.URISyntaxException | RuntimeException e) {
            return null;
        }
        i.setSelector(null);
        i.setClipData(null);
        i.setFlags((i.getFlags() & ~GRANT_FLAGS) | Intent.FLAG_ACTIVITY_NEW_TASK);
        if (AppRepo.targetsPicker(i)) return null;
        String self = c.getPackageName();
        String target = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        if (target != null) {
            if (target.equals(self) || !HomeKeys.allowed(c, target)) return null;
            return i;
        }
        android.content.pm.PackageManager pm = c.getPackageManager();
        if (rowPkg != null && !rowPkg.isEmpty()) {
            if (rowPkg.equals(self) || !HomeKeys.allowed(c, rowPkg)) return null;
            Intent scoped = new Intent(i).setPackage(rowPkg);
            if (resolveActivitySafe(pm, scoped) != null) return scoped;
            android.content.pm.ResolveInfo ri = resolveActivitySafe(pm, i);
            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                String resolvedPkg = ri.activityInfo.packageName;
                if (resolvedPkg.equals(self) || !HomeKeys.allowed(c, resolvedPkg)) return null;
                // Android's "Open with" list or a web browser isn't where the card came from: kept to
                // its own app, which opens at its start when it doesn't take the link
                if (!"android".equals(resolvedPkg) && !isBrowser(pm, i, resolvedPkg)) return i;
            }
            return scoped;
        }
        android.content.pm.ResolveInfo ri = resolveActivitySafe(pm, i);
        if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
            String resolvedPkg = ri.activityInfo.packageName;
            if (resolvedPkg.equals(self) || !HomeKeys.allowed(c, resolvedPkg)) return null;
        }
        return i;
    }

    /** {@code pkg} opens this web link as it would any other. */
    private static boolean isBrowser(android.content.pm.PackageManager pm, Intent link, String pkg) {
        String scheme = link.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
        return resolveActivitySafe(pm, new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg)) != null;
    }

    /**
     * Rewrites a YouTube Watch Next / Preview intent to open inside an alternate TV YouTube client
     * (SmartTube, TizenTube, Fire TV YouTube). Falls back to a clean {@code youtube.com/watch?v=}
     * URI if the raw rewritten intent does not resolve in {@code targetPkg}.
     */
    static Intent retargetYoutube(Context c, Intent src, String targetPkg) {
        if (src == null || targetPkg == null || targetPkg.isEmpty()) return null;
        if (c != null && !HomeKeys.allowed(c, targetPkg)) return null;
        Intent out = new Intent(src);
        out.setSelector(null);
        out.setClipData(null);
        out.setComponent(null);
        out.setPackage(targetPkg);
        out.setFlags((out.getFlags() & ~GRANT_FLAGS) | Intent.FLAG_ACTIVITY_NEW_TASK);
        if (c != null && resolveActivitySafe(c.getPackageManager(), out) == null) {
            String ytId = AuraLink.extractYoutubeId(src.getDataString());
            if (ytId != null) {
                Intent clean = youtubeVideoIntent(c, targetPkg, ytId);
                if (clean != null) return clean;
            }
        }
        return out;
    }

    /** True when {@code id} has the exact 11-character YouTube video ID shape. */
    static boolean isYoutubeVideoId(String id) {
        if (id == null || id.length() != 11) return false;
        for (int i = 0; i < 11; i++) {
            char ch = id.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** Direct watch intent for a YouTube video ID scoped to {@code pkg}, or null if unresolvable/disallowed. */
    static Intent youtubeVideoIntent(Context c, String pkg, String videoId) {
        if (c == null || pkg == null || !isYoutubeVideoId(videoId) || !HomeKeys.allowed(c, pkg)) return null;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + videoId))
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return resolveActivitySafe(c.getPackageManager(), i) != null ? i : null;
    }

    private static android.content.pm.ResolveInfo resolveActivitySafe(android.content.pm.PackageManager pm, Intent i) {
        if (pm == null || i == null) return null;
        try {
            return pm.resolveActivity(i, 0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A title as compared across sources: lower case, letters and digits only. */
    static String key(String title) {
        if (title == null) return "";
        String text = java.text.Normalizer.normalize(title.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFC);
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            if (Character.isLetterOrDigit(cp) || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK)
                result.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        // Keep existing ASCII IDs intact. An old empty key carries no information about its
        // original title and must never be treated as a wildcard or migrated by guesswork.
        return result.length() == 0 && !text.trim().isEmpty() ? "symbol:" + text.trim() : result.toString();
    }

    private static final java.util.regex.Pattern EPISODE_SUFFIX = java.util.regex.Pattern.compile(
            "(?:season[0-9]+(?:episode[0-9]+)?|s[0-9]+e[0-9]+|episode[0-9]+)");
    static boolean sameSeries(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        String shorter = a.length() < b.length() ? a : b;
        String longer = shorter == a ? b : a;
        return longer.startsWith(shorter) && EPISODE_SUFFIX.matcher(longer.substring(shorter.length())).matches();
    }

    /** Cache identity for the active profile (and a kids' profile's hidden-app set). */
    static String profileKey(Context c) {
        return Profiles.current(c) + (Profiles.kids(c) ? "/kids" + Prefs.hidden(c).hashCode() : "");
    }

    /** Normalized progress within the "partway through" band (2% to 95%); 0 otherwise. */
    static float progressOf(long pos, long dur) {
        if (dur <= 0 || pos <= 0) return 0f;
        float p = Math.min(1f, pos / (float) dur);
        return p >= 0.02f && p <= 0.95f ? p : 0f;
    }

    /** Trimmed description, omitted when blank or identical to the title. */
    static String cleanDesc(String title, String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        return s.isEmpty() || s.equalsIgnoreCase(title) ? null : s;
    }

    /** Remaining playback duration label shared across Watch Next, channels, previews and Watched. */
    static String timeLeft(long leftMin) {
        return leftMin < 60
                ? Words.get(R.string.min_left, leftMin)
                : Words.get(R.string.h_min_left, leftMin / 60, leftMin % 60);
    }

    /** Formats a consistent subtitle ("S1 · E1 · 20 min left" when partway, or episode/description). */
    static String subline(Item it, String season, String episode, String epTitle,
                          long pos, long dur, String fallback1, String fallback2) {
        List<String> parts = new ArrayList<>();
        if (season != null && !season.trim().isEmpty()) parts.add("S" + season.trim());
        if (episode != null && !episode.trim().isEmpty()) parts.add("E" + episode.trim());
        if (it.progress > 0f && dur > 0 && pos >= 0) {
            long left = Math.max(1, (dur - pos) / 60_000);
            it.leftMin = left;
            parts.add(timeLeft(left));
        } else if (epTitle != null && !epTitle.trim().isEmpty()) {
            parts.add(epTitle.trim());
        } else if (parts.isEmpty()) {
            String f1 = cleanDesc(it.title, fallback1);
            if (f1 != null) parts.add(f1);
            else {
                String f2 = cleanDesc(it.title, fallback2);
                if (f2 != null) parts.add(f2);
            }
        }
        return TextUtils.join("  ·  ", parts);
    }

    /**
     * Pictures already fetched from the web, by address, most recently used last. Watch Next and
     * the apps' rows are read again a minute later (or on the next press of Home) and name the same
     * pictures: they used to be downloaded and decoded again every time. Kept within a share of
     * what Android lets Aura use, and let go when memory runs short. Only web addresses: an app's
     * own content address can show a different picture tomorrow (a music app's "now playing").
     * Posters and show art saved on this TV share it, kept by their file and its date ({@link #picture}).
     */
    private static final java.util.LinkedHashMap<String, Bitmap> ART = new java.util.LinkedHashMap<>(32, 0.75f, true);
    private static long artBytes, artBudget;

    private static Bitmap kept(String uri) {
        synchronized (ART) {
            return ART.get(uri);
        }
    }

    private static void keep(String uri, Bitmap b) {
        synchronized (ART) {
            if (artBudget == 0) {
                // a tenth of the heap Android gives Aura; on a small TV, while home is on screen, no
                // more than a couple of screens' worth: the rest wait on disk (artOnDisk), read back in a moment
                int mb = (int) (Runtime.getRuntime().maxMemory() >> 20);
                artBudget = Math.max(6, Math.min(Ui.light ? 8 : 24, mb / 10)) * 1024L * 1024L;
            }
            Bitmap was = ART.put(uri, b);
            if (was != null) artBytes -= was.getByteCount();
            artBytes += b.getByteCount();
            java.util.Iterator<Map.Entry<String, Bitmap>> it = ART.entrySet().iterator();
            while (artBytes > artBudget && it.hasNext()) {
                Map.Entry<String, Bitmap> e = it.next();
                if (e.getKey().equals(uri)) continue;
                artBytes -= e.getValue().getByteCount();
                it.remove();
            }
        }
    }

    /**
     * A picture saved on this TV (a poster, a show's art), halved while it stays at least
     * {@code minWidth} wide, in 16-bit colour. Top Shelf, the stack and Control Center ask for the
     * same few again and again: each is read once, and again only when its file is written again.
     */
    static Bitmap picture(String path, int minWidth) {
        if (path == null || path.isEmpty()) return null;
        String key = "file:" + path + "@" + new java.io.File(path).lastModified();
        Bitmap b = kept(key);
        if (b != null) return b;
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= minWidth) o.inSampleSize *= 2;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        try {
            b = android.graphics.BitmapFactory.decodeFile(path, o);
        } catch (OutOfMemoryError e) {
            return null;
        }
        if (b != null) keep(key, b);
        return b;
    }

    /**
     * A picture saved on this TV, just large enough to cover {@code w} x {@code h} (a small view's
     * pixels, cropped to fill it), in 16-bit colour. Not kept with the others: its holder keeps it,
     * and the full-size copy is never read in whole for it.
     */
    static Bitmap picture(String path, int w, int h) {
        if (path == null || path.isEmpty() || w <= 0 || h <= 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        try {
            Bitmap b = BitmapFactory.decodeFile(path, o);
            return b == null ? null : shrink(b, Math.max(w / (float) b.getWidth(), h / (float) b.getHeight()));
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    /** {@code b} scaled by {@code s} (filtered) when that's a real saving; it never grows. */
    private static Bitmap shrink(Bitmap b, float s) {
        if (s >= 0.9f) return b;
        int w = Math.max(1, Math.round(b.getWidth() * s)), h = Math.max(1, Math.round(b.getHeight() * s));
        Bitmap out = Bitmap.createScaledBitmap(b, w, h, true);
        if (out != b) b.recycle();
        return out;
    }

    /**
     * The widest a Top Shelf or Smart Stack card ever needs a picture of this shape, in pixels.
     * Both set a picture much wider than the card is (16:9 art on a 3:1 card) whole on the right at
     * the card's height, and fill the card with one nearly as wide; so a picture is never drawn wider
     * than its own shape at 1/0.62 of a card's height (the shelf's threshold, the lower of the two),
     * nor wider than the widget row. A home tile showing it (Tiles.screen) is narrower than the floor.
     */
    static float cardWidth(float density, int bw, int bh) {
        float cardH = 142 * density, row = 816 * density;
        return Math.max(240 * density, Math.min(row, bw / (float) bh * cardH / 0.62f));
    }

    /** The kept pictures read from files under {@code dir} go: whoever showed them has gone. */
    static void forget(java.io.File dir) {
        String prefix = "file:" + dir.getPath();
        synchronized (ART) {
            java.util.Iterator<Map.Entry<String, Bitmap>> it = ART.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Bitmap> e = it.next();
                if (!e.getKey().startsWith(prefix)) continue;
                artBytes -= e.getValue().getByteCount();
                it.remove();
            }
        }
    }

    /** Short on memory: the kept pictures go (cards on show keep their own), without waiting on any background read. */
    static void trim() {
        synchronized (ART) {
            ART.clear();
            artBytes = 0;
        }
        // the apps' rows hold their posters too, and so does Top Shelf's list of what it found
        clearCache();
        TopShelf.clearCache();
    }

    /**
     * A picture, sharp enough for the widest card (half the screen across) and no larger: halved
     * only while it stays at least that wide, so a small thumbnail is never shrunk further.
     */
    static Bitmap load(Context c, String uri) {
        return load(c, uri, 0);
    }

    /** A song's cover: shown no larger than a couple of hundred dp, it needn't be kept at half the screen. */
    static final int COVER_PX = 512;

    /** The same, no wider than {@code maxPx} (0 for the widest card's size). */
    static Bitmap load(Context c, String uri, int maxPx) {
        boolean web = uri.startsWith("http");
        String key = maxPx > 0 ? uri + "@" + maxPx : uri;
        Bitmap had = web ? kept(key) : null;
        if (had != null) return had;
        Bitmap b = fetch(c, uri, maxPx);
        if (b != null && web) keep(key, b);
        return b;
    }

    /** Borrow Home art first. A negative decode bound caps both axes for the
     * visible library slots without creating a second in-memory poster cache. */
    static Bitmap shelfPicture(Context c, String uri, String local, int edge) {
        if (edge <= 0) return null;
        try {
            if (local != null && !local.isEmpty()) {
                File file = new File(local);
                Bitmap hit = kept("file:" + local + "@" + file.lastModified());
                return hit != null ? hit : decode(c, file, null, -edge);
            }
            if (uri == null || uri.isEmpty()) return null;
            String scheme = Uri.parse(uri).getScheme();
            if (!"https".equals(scheme) && !"http".equals(scheme)
                    && !"content".equals(scheme) && !"android.resource".equals(scheme)) return null;
            // Watch Next also supplies content URIs, which are not kept in the web LRU.
            // Borrow only the exact address from a fresh Home listing for this profile.
            String profile = profileKey(c);
            synchronized (CACHE_LOCK) {
                if (cached != null && profile.equals(cachedFor)
                        && android.os.SystemClock.elapsedRealtime() - cachedAt < 60_000) {
                    for (Item item : cached)
                        if (uri.equals(item.decodedFrom) && item.art != null && !item.art.isRecycled())
                            return item.art;
                }
            }
            Bitmap hit = uri.startsWith("http") ? kept(uri) : null;
            return hit != null ? hit : fetch(c, uri, -edge);
        } catch (RuntimeException | OutOfMemoryError unavailable) { return null; }
    }

    private static Bitmap fetch(Context c, String uri, int maxPx) {
        try {
            if (uri.startsWith("http")) {
                // decoded straight from the file when it waits on the TV, no copy of its bytes in between
                File saved = artOnDisk(c, uri);
                Bitmap b = savedFresh(saved) ? decode(c, saved, null, maxPx) : null;
                if (b != null) return b;
                // plain http is refused to Aura (Android's rule since 9): the same address asked
                // securely, as nearly every picture server answers there too (Stremio's add-ons hand out http)
                HttpURLConnection con = (HttpURLConnection) new URL(secure(uri)).openConnection();
                con.setConnectTimeout(8000);
                con.setReadTimeout(10_000);
                byte[] data;
                try (InputStream in = con.getInputStream()) {
                    data = readAll(in);
                } finally {
                    con.disconnect();
                }
                if (data == null) return null;
                saveArt(saved, data);
                return decode(c, null, data, maxPx);
            }
            byte[] data;
            try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
                data = readAll(in);
            }
            return data == null ? null : decode(c, null, data, maxPx);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** The picture in {@code file}, else in {@code data}, sharp enough for the widest card (or {@code maxPx}) and no larger. */
    private static Bitmap decode(Context c, File file, byte[] data, int maxPx) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        if (file != null) BitmapFactory.decodeFile(file.getPath(), o);
        else BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        if (maxPx < 0) {
            int edge = Math.max(o.outWidth, o.outHeight);
            while (edge / (o.inSampleSize * 2) >= -maxPx) o.inSampleSize *= 2;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = file != null ? BitmapFactory.decodeFile(file.getPath(), o)
                    : BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null || Math.max(b.getWidth(), b.getHeight()) <= -maxPx) return b;
            // Unlike Home's opportunistic shrink, the visible slots have a hard edge limit.
            float scale = -maxPx / (float) Math.max(b.getWidth(), b.getHeight());
            Bitmap bounded = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(scale * b.getWidth())),
                    Math.max(1, Math.round(scale * b.getHeight())), true);
            if (bounded != b) b.recycle();
            return bounded;
        }
        // half the screen's width is the most a card ever shows of a picture
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int want = maxPx > 0 ? maxPx : Math.max(480, Math.max(dm.widthPixels, dm.heightPixels) / 2);
        // a card's picture: no wider than the shelf or the stack ever draws one of its shape (its
        // height at a card's height, for 16:9 art): halving alone left a 1920 px still at 960 on a
        // 720p TV, twice what its card shows. A 4K window's density keeps 4K's share
        float card = maxPx > 0 ? want : Math.min(want, cardWidth(dm.density, o.outWidth, o.outHeight));
        while (o.outWidth / (o.inSampleSize * 2) >= card) o.inSampleSize *= 2;
        // 16-bit colour is half the memory, and on a card it looks the same; a picture with
        // transparent parts keeps its full depth, as Android ignores the preference for those
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b = file != null ? BitmapFactory.decodeFile(file.getPath(), o) : BitmapFactory.decodeByteArray(data, 0, data.length, o);
        return b == null || maxPx > 0 ? b : shrink(b, card / b.getWidth());
    }

    /**
     * {@code cols} of a listing and, last, whether each row is still shown: one you removed from the
     * TV's own home screen (Watch Next, an app's row) stays in the listing with "browsable" at 0. A
     * TV whose listings don't offer that column is read without it, rather than not at all.
     */
    static Cursor shown(Context c, Uri uri, String[] cols, String sort) {
        String[] with = java.util.Arrays.copyOf(cols, cols.length + 1);
        with[cols.length] = TvContract.PreviewPrograms.COLUMN_BROWSABLE;
        try {
            return c.getContentResolver().query(uri, with, null, null, sort);
        } catch (IllegalArgumentException | android.database.SQLException e) {
            return c.getContentResolver().query(uri, cols, null, null, sort);
        }
    }

    // Some TV providers reject package-scoped reads or return no rows for them.
    // The same permission and browsable filters apply on retry. The caller checks each package.
    private static Cursor previewCursor(Context c, Uri uri, String[] cols) {
        Uri all = TvContract.PreviewPrograms.CONTENT_URI;
        if (!all.equals(uri)) {
            Cursor scoped = null;
            try {
                scoped = shown(c, uri, cols, null);
                if (scoped != null && scoped.getCount() > 0) return scoped;
            } catch (IllegalArgumentException | android.database.SQLException unsupported) {
                // Retry without the optional query parameter.
            } catch (RuntimeException error) {
                if (scoped != null) scoped.close();
                throw error;
            }
            if (scoped != null) scoped.close();
        }
        return shown(c, all, cols, null);
    }

    /** The row was removed from the TV's home screen (see {@link #shown}). */
    static boolean removed(Cursor cur, int at) {
        return cur.getColumnCount() > at && !cur.isNull(at) && cur.getInt(at) == 0;
    }

    /** {@code uri} asked over https when it says http (except local loopback permitted by network_security_config). */
    static String secure(String uri) {
        if (uri == null || !uri.regionMatches(true, 0, "http://", 0, 7)) return uri;
        String rest = uri.substring(7).toLowerCase(Locale.ROOT);
        if (rest.startsWith("127.0.0.1:") || rest.startsWith("127.0.0.1/") || rest.equals("127.0.0.1")
                || rest.startsWith("localhost:") || rest.startsWith("localhost/") || rest.equals("localhost")) {
            return uri;
        }
        return "https://" + uri.substring(7);
    }

    /**
     * The pictures fetched from the web, as they came (a few dozen KB each), in Aura's cache: a
     * small TV lets the decoded ones go each time an app opens (onTrimMemory), and home coming back
     * reads them here in a moment instead of over the network. Two days unused, and a few MB at most.
     */
    private static final int ART_DAYS = 2, ART_FILES = 160;

    /** How many pictures wait on disk, counted once and then kept count of (-1 before). */
    private static int artFiles = -1;
    /** Guards the picture folder's count and pruning, apart from {@link #ART}, so trim() on the main thread never waits on disk. */
    private static final Object ART_DISK_LOCK = new Object();

    /** Where {@code uri}'s picture waits, named as Aura's other saved pictures are. */
    static File artOnDisk(Context c, String uri) {
        return new File(new File(c.getCacheDir(), "art"), Integer.toHexString(uri.hashCode()) + "_" + uri.length());
    }

    /**
     * There and under two days old. One still being shown is marked used once a day, so what's
     * on screen every day stays and what's no longer shown is what goes.
     */
    private static boolean savedFresh(File f) {
        long age = System.currentTimeMillis() - f.lastModified();
        if (!f.isFile() || age >= ART_DAYS * 86_400_000L) return false;
        //noinspection ResultOfMethodCallIgnored
        if (age > 86_400_000L) f.setLastModified(System.currentTimeMillis());
        return true;
    }

    private static void saveArt(File f, byte[] data) {
        File dir = f.getParentFile();
        if (dir == null || !dir.isDirectory() && !dir.mkdirs()) return;
        boolean had = f.isFile();
        if (!Watch.keep(f, data) || had) return;
        synchronized (ART_DISK_LOCK) {
            if (artFiles < 0) {
                String[] names = dir.list();
                artFiles = names != null ? names.length : 0;
            } else {
                artFiles++;
            }
            if (artFiles <= ART_FILES) return;
            // the least recently used go first, down to three quarters, so this isn't done for every picture
            File[] all = dir.listFiles();
            if (all == null) return;
            long[] used = new long[all.length];
            Integer[] order = new Integer[all.length];
            for (int i = 0; i < all.length; i++) {
                used[i] = all[i].lastModified();
                order[i] = i;
            }
            java.util.Arrays.sort(order, (x, y) -> Long.compare(used[x], used[y]));
            int keep = ART_FILES * 3 / 4, gone = 0;
            //noinspection ResultOfMethodCallIgnored
            for (int i = 0; i < all.length - keep; i++, gone++) all[order[i]].delete();
            artFiles = all.length - gone;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return null;
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        for (int n; (n = in.read(buf)) > 0; ) {
            bo.write(buf, 0, n);
            // no artwork is this big: something else is at that address
            if (bo.size() > 8 << 20) return null;
        }
        return bo.toByteArray();
    }
}

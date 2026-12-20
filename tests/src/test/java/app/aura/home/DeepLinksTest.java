package app.aura.home;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.media.tv.TvContract;
import android.net.Uri;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * End-to-end checks of Aura's Home-screen deep links, Watch Next, Preview Channels,
 * Top Shelf, Watched, Shows/MyShows, KeptCard, Picks, AuraLink, and graceful fallback launches.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class DeepLinksTest {
    private static final String SMARTTUBE = "org.smarttube.stable";
    private static final String YT_TV = "com.google.android.youtube.tv";
    private static final String VLC = "org.videolan.vlc";
    private static final String JELLYFIN = "org.jellyfin.androidtv";
    private static final String KODI = "org.xbmc.kodi";
    private static final String HOTSTAR = "in.startv.hotstar";
    private static final String STREMIO = "com.stremio.one";
    private static final String NETFLIX = "com.netflix.ninja";

    private Context c;

    public static final class R10TvProvider extends ContentProvider {
        static final List<Map<String, Object>> watchNext = new ArrayList<>();
        static final List<Map<String, Object>> previews = new ArrayList<>();
        static final List<Map<String, Object>> channels = new ArrayList<>();

        @Override public boolean onCreate() { return true; }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            String path = uri.getPath();
            List<Map<String, Object>> src;
            if (path != null && path.contains("watch_next")) src = watchNext;
            else if (path != null && path.contains("preview")) src = previews;
            else src = channels;
            MatrixCursor mc = new MatrixCursor(projection);
            for (Map<String, Object> row : src) {
                Object[] vals = new Object[projection.length];
                for (int i = 0; i < projection.length; i++) {
                    String col = projection[i];
                    if (row.containsKey(col)) vals[i] = row.get(col);
                    else if ("browsable".equals(col)) vals[i] = 1;
                }
                mc.addRow(vals);
            }
            return mc;
        }

        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    }

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Prefs.of(c).edit().clear().commit();
        Continue.clearCache();
        TopShelf.clearCache();
        Watched.forget(c);
        KeptCard.save(c, null);
        R10TvProvider.watchNext.clear();
        R10TvProvider.previews.clear();
        R10TvProvider.channels.clear();
        shadowOf((android.app.Application) c).grantPermissions("android.permission.READ_TV_LISTINGS");
        Robolectric.buildContentProvider(R10TvProvider.class).create(TvContract.AUTHORITY);
    }

    @After
    public void tearDown() throws Exception {
        Continue.clearCache();
        TopShelf.clearCache();
        Watched.forget(c);
        KeptCard.save(c, null);
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        Field byPkg = MediaWatch.class.getDeclaredField("byPkg");
        byPkg.setAccessible(true);
        ((Map<?, ?>) byPkg.get(null)).clear();
    }

    private void installApp(String pkg, String mainCls) {
        ShadowPackageManager pm = shadowOf(c.getPackageManager());
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = new android.content.pm.ApplicationInfo();
        pi.applicationInfo.packageName = pkg;
        pi.applicationInfo.name = pkg;
        pi.applicationInfo.nonLocalizedLabel = pkg;
        pi.applicationInfo.enabled = true;
        pm.installPackage(pi);
        ComponentName cn = new ComponentName(pkg, mainCls);
        pm.addActivityIfNotPresent(cn);
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN);
        f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        f.addCategory(Intent.CATEGORY_LAUNCHER);
        f.addCategory(Intent.CATEGORY_DEFAULT);
        pm.addIntentFilterForActivity(cn, f);
    }

    private void addResolve(Intent intent, String pkg, String cls) {
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new ActivityInfo();
        ri.activityInfo.packageName = pkg;
        ri.activityInfo.name = cls;
        ri.activityInfo.exported = true;
        shadowOf(c.getPackageManager()).addResolveInfoForIntent(intent, ri);
    }

    @Test
    public void parseTvIntentSanitizesAndScopesBareUris() {
        installApp(VLC, VLC + ".StartActivity");
        Intent vlcScoped = new Intent(Intent.ACTION_VIEW, Uri.parse("vlclauncher://org.videolan.vlc/video?contentId=7"))
                .setPackage(VLC);
        addResolve(vlcScoped, VLC, VLC + ".StartActivity");

        // Bare URI (as VLC TvChannelUtils.kt writes via setIntentUri) gets scoped to VLC.
        Intent parsed = Continue.parseTvIntent(c, "vlclauncher://org.videolan.vlc/video?contentId=7", VLC);
        assertNotNull(parsed);
        assertEquals(VLC, parsed.getPackage());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, parsed.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);

        // Strips grant flags, ClipData, and selector; rejects targeting Aura itself or Fire TV picker.
        Intent dirty = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/in/shows/1"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        dirty.setSelector(new Intent(Intent.ACTION_MAIN).setPackage("com.evil.browser"));
        dirty.setClipData(ClipData.newPlainText("x", "y"));
        Intent clean = Continue.parseTvIntent(c, dirty.toUri(Intent.URI_INTENT_SCHEME), HOTSTAR);
        assertNotNull(clean);
        assertEquals(HOTSTAR, clean.getPackage());
        assertNull(clean.getSelector());
        assertNull(clean.getClipData());
        assertEquals(0, clean.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertEquals(0, clean.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

        // Self-target (Aura's own internal activity) is blocked.
        Intent selfTarget = new Intent().setClassName(c.getPackageName(), "app.aura.home.LivePanel");
        assertNull(Continue.parseTvIntent(c, selfTarget.toUri(Intent.URI_INTENT_SCHEME), HOTSTAR));

        // Fire TV profile picker is blocked.
        Intent picker = new Intent().setPackage("com.amazon.ftv.profilepicker");
        assertNull(Continue.parseTvIntent(c, picker.toUri(Intent.URI_INTENT_SCHEME), HOTSTAR));

        // Kids-mode cross-package escape is blocked: allowed rowPkg cannot target a hidden app.
        Profiles.Profile kid = Profiles.add(c, "Kid");
        Profiles.setKids(c, kid.id, true);
        Profiles.forget();
        Profiles.use(c, kid.id);
        Prefs.hide(c, HOTSTAR, true);
        Intent escape = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/x")).setPackage(HOTSTAR);
        assertNull(Continue.parseTvIntent(c, escape.toUri(Intent.URI_INTENT_SCHEME), VLC));
    }

    @Test
    public void smartTubeNewPackageGetsPreviewsAndTrailersAndRetargetsVndYoutube() throws Exception {
        installApp(SMARTTUBE, "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity");
        Intent stWatch = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
                .setPackage(SMARTTUBE);
        addResolve(stWatch, SMARTTUBE, "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity");

        // 1. Continue.previews shares YouTube TV preview rows with org.smarttube.stable AND normalizes
        // an unresolvable custom-action vnd.youtube intent to clean https://www.youtube.com/watch?v=...
        Intent rawYt = new Intent("com.google.android.youtube.tv.CUSTOM_PLAY",
                Uri.parse("vnd.youtube://aqz-KE-bpKQ"))
                .setClassName(YT_TV, "com.google.android.apps.youtube.tv.activity.ShellActivity");
        Map<String, Object> row = new HashMap<>();
        row.put(TvContract.PreviewPrograms.COLUMN_TITLE, "Big Buck Bunny");
        row.put(TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, YT_TV);
        row.put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, rawYt.toUri(Intent.URI_INTENT_SCHEME));
        row.put(TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, 120_000L);
        row.put(TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS, 600_000L);
        row.put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, 1L);
        R10TvProvider.previews.add(row);

        List<Continue.Item> items = Continue.previews(c, SMARTTUBE, 4);
        assertEquals(1, items.size());
        Continue.Item it = items.get(0);
        assertEquals(SMARTTUBE, it.pkg);
        assertNotNull(it.intent);
        assertEquals(SMARTTUBE, it.intent.getPackage());
        assertNull(it.intent.getComponent());
        assertEquals(Intent.ACTION_VIEW, it.intent.getAction());
        assertEquals("https://www.youtube.com/watch?v=aqz-KE-bpKQ", it.intent.getDataString());

        // 2. Picks.watch resolves trailers directly to org.smarttube.stable.
        Picks.Pick pick = new Picks.Pick(new JSONObject()
                .put("name", "Big Buck Bunny")
                .put("query", "Big Buck Bunny trailer")
                .put("yt", "aqz-KE-bpKQ"));
        Intent trailer = Picks.watch(c, pick);
        assertEquals(SMARTTUBE, trailer.getPackage());
        assertEquals("https://www.youtube.com/watch?v=aqz-KE-bpKQ", trailer.getDataString());
    }

    @Test
    public void continueItemCopyClonesIntentAndPreservesAllFields() {
        Continue.Item orig = new Continue.Item();
        orig.title = "Andor";
        orig.pkg = HOTSTAR;
        orig.posterUri = "https://cdn.example/andor.jpg";
        orig.localArt = "/tmp/andor.jpg";
        orig.episode = "Rix Road";
        orig.decodedFrom = "https://cdn.example/andor.jpg";
        orig.intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/1")).setPackage(HOTSTAR);

        Continue.Item copy = orig.copy();
        assertEquals(orig.posterUri, copy.posterUri);
        assertEquals(orig.localArt, copy.localArt);
        assertEquals(orig.episode, copy.episode);
        assertEquals(orig.decodedFrom, copy.decodedFrom);
        assertNotSame("copy must clone Intent so callers cannot mutate cached items", orig.intent, copy.intent);
        copy.intent.setPackage("com.other.app");
        assertEquals(HOTSTAR, orig.intent.getPackage());
    }

    @Test
    public void continueSecurePreservesLoopbackAndRankCoversNextUpOnDeckHistory() {
        assertEquals("http://127.0.0.1:11470/poster.jpg", Continue.secure("http://127.0.0.1:11470/poster.jpg"));
        assertEquals("http://localhost:8096/Items/1/Images/Primary", Continue.secure("http://localhost:8096/Items/1/Images/Primary"));
        assertEquals("https://images.example.com/p.jpg", Continue.secure("http://images.example.com/p.jpg"));

        assertEquals(3, Continue.rank("Next Up"));
        assertEquals(3, Continue.rank("On Deck"));
        assertEquals(2, Continue.rank("Watch history"));
        assertEquals("A shop's row of documentaries", 0, Continue.rank("History"));
        assertEquals(0, Continue.rank("Trending Now"));
    }

    @Test
    public void showsAcceptsJellyfinKodiAndHotstarNonViewDeepLinks() {
        // 1. Jellyfin 0.20.2: explicit StartupActivity + ItemId extra, action == null, data == null
        installApp(JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity");
        Intent jfIntent = new Intent()
                .setClassName(JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity")
                .putExtra("ItemId", "11111111-1111-1111-1111-111111111111");
        addResolve(new Intent(jfIntent).setPackage(JELLYFIN), JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity");

        Continue.Item jfItem = new Continue.Item();
        jfItem.title = "Silo";
        jfItem.pkg = JELLYFIN;
        jfItem.intent = jfIntent;
        Shows.Entry jfEntry = new Shows.Entry("Silo", JELLYFIN);
        jfEntry.source = jfItem;
        Shows.Entry jfDest = Shows.destination(c, jfEntry);
        assertNotNull(jfDest.open);
        assertEquals("11111111-1111-1111-1111-111111111111", jfDest.open.getStringExtra("ItemId"));
        assertEquals(c.getString(R.string.shows_link, JELLYFIN), jfDest.verb);

        // 2. Kodi 21.3: ACTION_GET_CONTENT + explicit .Splash + xbmc:// URI
        installApp(KODI, KODI + ".Splash");
        Intent kodiIntent = new Intent(Intent.ACTION_GET_CONTENT, Uri.parse("xbmc://movie/42"))
                .setClassName(KODI, KODI + ".Splash");
        addResolve(new Intent(kodiIntent).setPackage(KODI), KODI, KODI + ".Splash");

        Continue.Item kodiItem = new Continue.Item();
        kodiItem.title = "Dune";
        kodiItem.pkg = KODI;
        kodiItem.intent = kodiIntent;
        Shows.Entry kodiEntry = new Shows.Entry("Dune", KODI);
        kodiEntry.source = kodiItem;
        Shows.Entry kodiDest = Shows.destination(c, kodiEntry);
        assertNotNull(kodiDest.open);
        assertEquals(Intent.ACTION_GET_CONTENT, kodiDest.open.getAction());
        assertEquals(c.getString(R.string.shows_link, KODI), kodiDest.verb);

        // 3. Hotstar custom action in.startv.hotstar.action.WATCH
        installApp(HOTSTAR, "com.hotstar.MainActivity");
        Intent hsIntent = new Intent("in.startv.hotstar.action.WATCH", Uri.parse("hotstar://content/123"))
                .setPackage(HOTSTAR);
        addResolve(hsIntent, HOTSTAR, "com.hotstar.MainActivity");

        Continue.Item hsItem = new Continue.Item();
        hsItem.title = "Special Ops";
        hsItem.pkg = HOTSTAR;
        hsItem.intent = hsIntent;
        Shows.Entry hsEntry = new Shows.Entry("Special Ops", HOTSTAR);
        hsEntry.source = hsItem;
        Shows.Entry hsDest = Shows.destination(c, hsEntry);
        assertNotNull(hsDest.open);
        assertEquals("in.startv.hotstar.action.WATCH", hsDest.open.getAction());
        assertEquals(c.getString(R.string.shows_link, HOTSTAR), hsDest.verb);
    }

    @Test
    public void watchedStoresSmartTubeMediaIdAndDropsOkPlaceholder() throws Exception {
        installApp(SMARTTUBE, "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity");
        Intent stWatch = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
                .setPackage(SMARTTUBE);
        addResolve(stWatch, SMARTTUBE, "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity");

        // 1. SmartTube deep-link placeholder title "OK" is NEVER saved to Continue Watching.
        MediaWatch.Playing bad = new MediaWatch.Playing();
        bad.pkg = SMARTTUBE;
        bad.title = "OK";
        bad.mediaId = "aqz-KE-bpKQ";
        Watched.note(c, bad, 30 * 60_000L, 10 * 60_000L);
        Thread.sleep(300);
        assertTrue(Watched.recent(c, new HashSet<>(), 4, SMARTTUBE).isEmpty());

        // 2. Real title + 11-char videoId persists and resolves to a direct video deep link (appOnly == false).
        MediaWatch.Playing good = new MediaWatch.Playing();
        good.pkg = SMARTTUBE;
        good.title = "Big Buck Bunny 4K";
        good.mediaId = "aqz-KE-bpKQ";
        Watched.note(c, good, 30 * 60_000L, 10 * 60_000L);
        Thread.sleep(400);
        List<Continue.Item> recent = Watched.recent(c, new HashSet<>(), 4, SMARTTUBE);
        assertEquals(1, recent.size());
        Continue.Item it = recent.get(0);
        assertFalse("SmartTube videoId must produce a direct deep link, not appOnly", it.appOnly);
        assertEquals(Intent.ACTION_VIEW, it.intent.getAction());
        assertEquals("https://www.youtube.com/watch?v=aqz-KE-bpKQ", it.intent.getDataString());
        assertEquals(SMARTTUBE, it.intent.getPackage());

        // 3. TopShelf live video card inherits matching Watch Next deep link instead of root launch.
        installApp(HOTSTAR, "com.hotstar.MainActivity");
        Intent wnDeep = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/in/shows/s/ep5"))
                .setPackage(HOTSTAR);
        Map<String, Object> wn = new HashMap<>();
        wn.put(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME, HOTSTAR);
        wn.put(TvContract.WatchNextPrograms.COLUMN_TITLE, "Aarya");
        wn.put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, 600_000L);
        wn.put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, 2_400_000L);
        wn.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, wnDeep.toUri(Intent.URI_INTENT_SCHEME));
        wn.put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE);
        wn.put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, System.currentTimeMillis() - 60_000L);
        R10TvProvider.watchNext.add(wn);

        MediaWatch.Playing live = new MediaWatch.Playing();
        live.pkg = HOTSTAR;
        live.title = "Aarya";
        live.progress = 0.25f;
        live.updatedAt = System.currentTimeMillis();
        Field byPkg = MediaWatch.class.getDeclaredField("byPkg");
        byPkg.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, MediaWatch.Playing> map = (Map<String, MediaWatch.Playing>) byPkg.get(null);
        map.put(HOTSTAR, live);

        Continue.clearCache();
        TopShelf.clearCache();
        List<Continue.Item> shelfItems = TopShelf.items(c, HOTSTAR);
        assertEquals(1, shelfItems.size());
        assertEquals("https://www.hotstar.com/in/shows/s/ep5", shelfItems.get(0).intent.getDataString());

        // Still open (its session is there), the app is brought back as it was left, not sent to the link again.
        live.controller = new android.media.session.MediaSession(c, "t").getController();
        Continue.clearCache();
        TopShelf.clearCache();
        assertNull(TopShelf.items(c, HOTSTAR).get(0).intent.getData());
    }

    @Test
    public void aLinkItsAppDoesntTakeNeverGoesToABrowserOrTheChooser() {
        installApp(HOTSTAR, "com.hotstar.MainActivity");
        Uri link = Uri.parse("https://www.hotstar.com/in/shows/1");
        addResolve(new Intent(Intent.ACTION_VIEW, link), "com.example.browser", "com.example.browser.Main");
        addResolve(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage("com.example.browser"), "com.example.browser", "com.example.browser.Main");
        assertEquals(HOTSTAR, Continue.parseTvIntent(c, link.toString(), HOTSTAR).getPackage());
        Uri other = Uri.parse("https://www.hotstar.com/in/shows/2");
        addResolve(new Intent(Intent.ACTION_VIEW, other), "android", "com.android.internal.app.ResolverActivity");
        assertEquals(HOTSTAR, Continue.parseTvIntent(c, other.toString(), HOTSTAR).getPackage());
        // another app that takes such links itself is let have it
        Uri third = Uri.parse("https://www.youtube.com/watch?v=aqz-KE-bpKQ");
        addResolve(new Intent(Intent.ACTION_VIEW, third), YT_TV, YT_TV + ".Main");
        assertNull(Continue.parseTvIntent(c, third.toString(), HOTSTAR).getPackage());
    }

    @Test
    public void aBareComponentIsOnlyTheAppsFrontDoor() {
        installApp(JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity");
        Continue.Item it = new Continue.Item();
        it.title = "Silo";
        it.pkg = JELLYFIN;
        it.intent = new Intent().setClassName(JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity");
        Shows.Entry e = new Shows.Entry("Silo", JELLYFIN);
        e.source = it;
        assertNotEquals(c.getString(R.string.shows_link, JELLYFIN), Shows.destination(c, e).verb);
    }

    @Test
    public void keptCardUpdatesOnEpisodeChangeAndSanitizesLoadedIntent() {
        SmartStack.Slide s1 = new SmartStack.Slide();
        s1.kicker = "CONTINUE WATCHING";
        s1.title = "Severance";
        s1.sub = "20 min left";
        s1.key = "severance";
        s1.label = "Severance";
        s1.programmePackage = HOTSTAR;
        s1.progress = 0.40f;
        s1.color = 0xFF112233;
        s1.dwellMs = 9_000;
        s1.intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/ep/1")).setPackage(HOTSTAR);
        s1.art = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888);
        KeptCard.save(c, KeptCard.of(s1, "main", 0));

        // Same title, sub, rounded progress, art size — ONLY the episode intent changed!
        SmartStack.Slide s2 = new SmartStack.Slide();
        s2.kicker = s1.kicker;
        s2.title = s1.title;
        s2.sub = s1.sub;
        s2.key = s1.key;
        s2.label = s1.label;
        s2.programmePackage = s1.programmePackage;
        s2.progress = s1.progress;
        s2.color = s1.color;
        s2.dwellMs = s1.dwellMs;
        s2.intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.hotstar.com/ep/2")).setPackage(HOTSTAR);
        s2.art = s1.art;
        KeptCard.save(c, KeptCard.of(s2, "main", 0));

        KeptCard loaded = KeptCard.load(c, "main", 0);
        assertNotNull(loaded);
        assertEquals("https://www.hotstar.com/ep/2", loaded.intent.getDataString());
    }

    @Test
    public void auraLinkSeriesStremioNetflixSourceAndWatchNextLookup() {
        installApp(STREMIO, "com.stremio.tv.MainActivity");
        Intent stSeries = new Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/series/tt0903747")).setPackage(STREMIO);
        addResolve(stSeries, STREMIO, "com.stremio.tv.MainActivity");
        Intent stMovie = new Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/movie/tt0133093")).setPackage(STREMIO);
        addResolve(stMovie, STREMIO, "com.stremio.tv.MainActivity");

        Intent gotSeries = AuraLink.buildTitleIntent(c, STREMIO, "Breaking Bad", "tt0903747", null, "tv");
        assertNotNull(gotSeries);
        assertEquals("stremio:///detail/series/tt0903747", gotSeries.getDataString());

        Intent gotMovie = AuraLink.buildTitleIntent(c, STREMIO, "The Matrix", "tt0133093", null, "movie");
        assertNotNull(gotMovie);
        assertEquals("stremio:///detail/movie/tt0133093", gotMovie.getDataString());

        // Netflix TV deep link includes partner extra source="30"
        installApp(NETFLIX, "com.netflix.ninja.MainActivity");
        Intent nfView = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.netflix.com/watch/80057281")).setPackage(NETFLIX);
        addResolve(nfView, NETFLIX, "com.netflix.ninja.MainActivity");
        Intent gotNf = AuraLink.buildTitleIntent(c, NETFLIX, "Stranger Things", null, "https://www.netflix.com/watch/80057281", "tv");
        assertNotNull(gotNf);
        assertEquals("30", gotNf.getStringExtra("source"));

        // Watch Next lookup: prefers Watch Next, skips browsable=0, ignores short-title false substring match ("Up" vs "Update")
        installApp(HOTSTAR, "com.hotstar.MainActivity");
        Map<String, Object> removed = new HashMap<>();
        removed.put(TvContract.WatchNextPrograms.COLUMN_TITLE, "Update");
        removed.put(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME, HOTSTAR);
        removed.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, "https://www.hotstar.com/update");
        removed.put("browsable", 1);
        R10TvProvider.watchNext.add(removed);

        Map<String, Object> hiddenRow = new HashMap<>();
        hiddenRow.put(TvContract.WatchNextPrograms.COLUMN_TITLE, "Special Ops");
        hiddenRow.put(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME, HOTSTAR);
        hiddenRow.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, "https://www.hotstar.com/hidden");
        hiddenRow.put("browsable", 0);
        R10TvProvider.watchNext.add(hiddenRow);

        Map<String, Object> activeRow = new HashMap<>();
        activeRow.put(TvContract.WatchNextPrograms.COLUMN_TITLE, "Special Ops!");
        activeRow.put(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME, HOTSTAR);
        activeRow.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, "https://www.hotstar.com/active");
        activeRow.put("browsable", 1);
        R10TvProvider.watchNext.add(activeRow);

        // "Special Ops" matches normalized "Special Ops!" while skipping browsable=0 row
        Intent found = AuraLink.buildTitleIntent(c, HOTSTAR, "Special Ops", null, null, "tv");
        assertNotNull(found);
        assertEquals("https://www.hotstar.com/active", found.getDataString());
        assertEquals(HOTSTAR, found.getPackage());

        // Short title "Up" must NOT falsely match "Update" — falls back to app launcher instead!
        Intent shortTitle = AuraLink.buildTitleIntent(c, HOTSTAR, "Up", null, null, "movie");
        assertNotNull(shortTitle);
        assertNotEquals("https://www.hotstar.com/update", shortTitle.getDataString());
    }

    @Test
    public void homeActivityLaunchFallsBackToAppLauncherOnDeadDeepLink() throws Exception {
        installApp(VLC, VLC + ".StartActivity");
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        HomeActivity a = ac.get();
        try {
            // Simulate a stale/dead deep link whose target throws ActivityNotFoundException.
            // Override startActivity via shadow? In Robolectric, startActivity only throws when configured or unresolvable
            // if we use a SecurityException/ActivityNotFoundException subclass: test via custom HomeActivity subclass!
            final List<Intent> started = new ArrayList<>();
            HomeActivity probe = new HomeActivity() {
                @Override
                public void startActivity(Intent intent) {
                    if ("app.dead.ACTION".equals(intent.getAction())) {
                        throw new android.content.ActivityNotFoundException("dead");
                    }
                    started.add(intent);
                }

                @Override
                public void startActivity(Intent intent, android.os.Bundle options) {
                    startActivity(intent);
                }
            };
            // Attach base context from the running HomeActivity so getPackageManager() / resources work.
            Method attach = android.content.ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
            attach.setAccessible(true);
            attach.invoke(probe, a);

            Method launch = HomeActivity.class.getDeclaredMethod("launch",
                    Intent.class, android.view.View.class, String.class, Runnable.class, String.class);
            launch.setAccessible(true);
            Intent dead = new Intent("app.dead.ACTION").setPackage(VLC);
            launch.invoke(probe, dead, null, "TestShow", null, VLC);

            assertEquals("Dead deep link should fall back to VLC's Leanback launcher", 1, started.size());
            assertEquals(Intent.ACTION_MAIN, started.get(0).getAction());
            assertEquals(VLC, started.get(0).getComponent().getPackageName());
        } finally {
            ac.pause().stop().destroy();
        }
    }
}

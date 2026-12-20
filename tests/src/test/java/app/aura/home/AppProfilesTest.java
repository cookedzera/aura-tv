package app.aura.home;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowMediaController;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class, qualifiers = "w960dp-h540dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class AppProfilesTest {

    private static MediaController bind(MediaSession session, PlaybackState st, MediaMetadata md) {
        MediaController mc = session.getController();
        ShadowMediaController sc = Shadows.shadowOf(mc);
        sc.setPlaybackState(st);
        sc.setMetadata(md);
        return mc;
    }

    private static MediaWatch.Playing makePlaying(MediaController mc, String pkg, String title, String by, boolean playing) {
        MediaWatch.Playing p = new MediaWatch.Playing();
        p.controller = mc;
        p.pkg = pkg;
        p.title = title;
        p.by = by;
        p.playing = playing;
        return p;
    }

    @Test
    public void unknownAppsFallBackCleanlyToMediaSessionOnly() {
        PlayerApps.Profile p = PlayerApps.of("com.example.brandnewtvapp");
        assertSame(PlayerApps.UNKNOWN, p);
        assertEquals(PlayerApps.MENU_AURA, p.menu);
        assertFalse(p.isVideo());
        assertFalse(p.isMusic());
        assertFalse(p.noTailNext());
        assertFalse(p.hasKodiRpc());
        assertEquals(0L, p.denyActions);
        assertEquals(25_000L, PlayerApps.tailMs("com.example.brandnewtvapp"));
        assertFalse(HomeKeys.needsMenu("com.example.brandnewtvapp"));
        assertFalse(HomeKeys.isPlayer("com.example.brandnewtvapp"));
    }

    @Test
    public void kodiMasksBrokenMinusOneSpeedAndKeepsSeekOnShortVideos() {
        Context ctx = RuntimeEnvironment.getApplication();
        MediaSession session = new MediaSession(ctx, "kodi-test");
        try {
            // Kodi 21.3 sets actions = -1L (all bits) and can report negative position (-76) at start.
            PlaybackState st = new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, -76L, 1.0f, SystemClock.elapsedRealtime())
                    .setActions(-1L)
                    .build();
            MediaMetadata md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "TestShow.S01E01.mkv")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L) // 3 min (< 12 min SONG_MS)
                    .build();
            MediaController mc = bind(session, st, md);

            Player player = new Player(ctx, makePlaying(mc, "org.xbmc.kodi",
                    "TestShow.S01E01.mkv", null, true));
            assertFalse("Kodi never implements onSetPlaybackSpeed", player.speeds());
            assertFalse("3-min Kodi video must not be misclassified as song", player.song());
            assertTrue("Kodi must keep -10s/+10s seek on short videos", player.seeks());
            assertEquals("Negative Kodi position clamps to 0", 0L, player.position());
            assertTrue(player.profile.hasKodiRpc());
        } finally {
            session.release();
        }
    }

    @Test
    public void smartTubeNewPackageIdsRecognizedAndShortVideosKeepSeek() {
        Context ctx = RuntimeEnvironment.getApplication();
        String[] pkgs = {
                "org.smarttube.stable",
                "org.smarttube.beta",
                "app.smarttube.fdroid",
                "com.liskovsoft.smarttubetv",
                "com.liskovsoft.smarttubetv.beta",
                "com.teamsmart.videomanager.tv"
        };
        for (String pkg : pkgs) {
            assertTrue(pkg + " must be YouTube engine", MediaWatch.isYoutubeEngine(pkg));
            assertTrue(pkg + " must be SmartTube", PlayerApps.isSmartTube(pkg));
            assertTrue(pkg + " must be player menu policy", HomeKeys.isPlayer(pkg));
            assertTrue(pkg + " must keep Menu in browse lists", HomeKeys.needsMenu(pkg));
            assertTrue(pkg + " must detect OK placeholder title", PlayerApps.isPlaceholderTitle(pkg, "OK"));
        }

        // SmartTube 32.97 sets actions=2360191 (includes NEXT, no SPEED) on 10m34s Big Buck Bunny.
        MediaSession session = new MediaSession(ctx, "smarttube-test");
        try {
            PlaybackState st = new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 12_000L, 1.0f, SystemClock.elapsedRealtime())
                    .setActions(2360191L)
                    .build();
            MediaMetadata md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "OK")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, 634_000L) // 10m34s < 12m
                    .build();
            MediaController mc = bind(session, st, md);

            Player player = new Player(ctx, makePlaying(mc, "org.smarttube.stable",
                    "OK", null, true));
            assertFalse("10m34s SmartTube video must not be treated as song", player.song());
            assertTrue("SmartTube must keep -10s/+10s seek", player.seeks());
            assertFalse("SmartTube ExoPlayer 2.10.6 does not advertise speed", player.speeds());
            assertTrue("SmartTube Next works", player.can(Player.NEXT));
        } finally {
            session.release();
        }
    }

    @Test
    public void vlcPlaceholderAlbumAllowsMenuAndStripsDummyArtist() {
        PlaybackState playing = new PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 5_000L, 1.0f)
                .build();
        MediaMetadata vlcVideo = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "TestShow S01E01")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Unknown Album")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Unknown Artist")
                .build();
        MediaMetadata realMusic = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Time")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "The Dark Side of the Moon")
                .build();

        assertTrue("VLC 'Unknown Album' on local video counts as film for Menu key",
                MediaWatch.filmOn(playing, vlcVideo));
        assertFalse("Real album still treated as music behind lists",
                MediaWatch.filmOn(playing, realMusic));
        assertTrue(PlayerApps.isPlaceholderMeta("Unknown Artist"));
        assertTrue(PlayerApps.isPlaceholderMeta("Unknown Album"));
        assertFalse(PlayerApps.isPlaceholderMeta("HBO"));
    }

    @Test
    public void localSingleFilePlayersHideFakeTailNextAndNovaNegativePositionStaysZero() {
        Context ctx = RuntimeEnvironment.getApplication();
        // Just Player 0.220: actions=7339995 (Play/Pause/Seek/Speed, no Next), single-file local MKV.
        MediaSession jp = new MediaSession(ctx, "justplayer-test");
        MediaSession nova = new MediaSession(ctx, "nova-test");
        try {
            MediaController jpMc = bind(jp,
                    new PlaybackState.Builder()
                            .setState(PlaybackState.STATE_PLAYING, 15_000L, 1.0f, SystemClock.elapsedRealtime())
                            .setActions(7339995L)
                            .build(),
                    new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, "TestShow S01E01")
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000L)
                            .build());
            Player jpPlayer = new Player(ctx, makePlaying(jpMc, "com.brouken.player",
                    "TestShow S01E01", null, true));
            assertTrue(jpPlayer.seeks());
            assertTrue(jpPlayer.speeds());
            assertFalse("Just Player must not show fake tail-seek Next button", jpPlayer.canTailNext());
            assertFalse(jpPlayer.can(Player.NEXT));

            // Nova 6.6.14: actions=515 (Stop|Pause|PlayPause), position=-1 (PLAYBACK_POSITION_UNKNOWN).
            MediaController novaMc = bind(nova,
                    new PlaybackState.Builder()
                            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f,
                                    SystemClock.elapsedRealtime() - 50_000L)
                            .setActions(515L)
                            .build(),
                    new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, "TestShow.S01E01")
                            .build());
            Player novaPlayer = new Player(ctx, makePlaying(novaMc, "org.courville.nova",
                    "TestShow.S01E01", null, true));
            assertFalse(novaPlayer.seeks());
            assertFalse(novaPlayer.speeds());
            assertFalse(novaPlayer.canTailNext());
            assertEquals("Unknown position (-1) must not drift with elapsed time", 0L, novaPlayer.position());
        } finally {
            jp.release();
            nova.release();
        }
    }

    @Test
    public void menuPolicySkipIdsTailMsAndMusicTableStayConsistent() {
        Context ctx = RuntimeEnvironment.getApplication();
        assertEquals(28_500L, Player.tail("in.startv.hotstar", 30_000L));
        assertEquals(28_500L, Player.tail("com.stremio.one", 30_000L));
        assertEquals(28_500L, Player.tail("com.sonyliv", 30_000L));
        assertEquals(5_000L, Player.tail("com.netflix.ninja", 30_000L));
        assertArrayEquals(new String[]{"skip_intro", "skip_recap", "next_content"},
                PlayerApps.skipIds("in.startv.hotstar"));
        assertArrayEquals(new String[]{"btnSkipIntro", "next_episode_btn"},
                PlayerApps.skipIds("com.sonyliv"));
        assertTrue(Watched.listening(ctx, "com.spotify.tv.android"));
        assertFalse(Watched.listening(ctx, "org.xbmc.kodi"));
        assertTrue(HomeKeys.needsMenu("ar.tvplayer.tv"));
        assertFalse(HomeKeys.isPlayer("ar.tvplayer.tv"));
        assertFalse(HomeKeys.needsMenu("com.stremio.one"));
    }

    @Test
    public void kodiRpcLoopbackQueriesTracksAndCyclesSubtitlesAndAudio() throws Exception {
        final List<String> seenMethods = Collections.synchronizedList(new ArrayList<String>());
        final AtomicInteger connections = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        connections.incrementAndGet();
                        InputStream in = client.getInputStream();
                        OutputStream out = client.getOutputStream();
                        String raw;
                        while ((raw = KodiRpc.readJsonObject(in)) != null) {
                            JSONObject req = new JSONObject(raw);
                            int id = req.getInt("id");
                            String method = req.getString("method");
                            seenMethods.add(method);
                            // Prepend an unsolicited Kodi notification before Player.GetActivePlayers to verify framing.
                            if ("Player.GetActivePlayers".equals(method)) {
                                String notif = "{\"jsonrpc\":\"2.0\",\"method\":\"Player.OnAVChange\",\"params\":{}}";
                                out.write(notif.getBytes(StandardCharsets.UTF_8));
                                JSONObject resp = new JSONObject()
                                        .put("jsonrpc", "2.0").put("id", id)
                                        .put("result", new JSONArray().put(new JSONObject().put("playerid", 1).put("type", "video")));
                                out.write(resp.toString().getBytes(StandardCharsets.UTF_8));
                            } else if ("Player.GetProperties".equals(method)) {
                                JSONObject res = new JSONObject()
                                        .put("live", false)
                                        .put("subtitleenabled", true)
                                        .put("currentsubtitle", new JSONObject().put("index", 0).put("language", "eng").put("name", "English"))
                                        .put("subtitles", new JSONArray()
                                                .put(new JSONObject().put("index", 0).put("language", "eng").put("name", "English"))
                                                .put(new JSONObject().put("index", 1).put("language", "fre").put("name", "French")))
                                        .put("currentaudiostream", new JSONObject().put("index", 0).put("language", "eng").put("name", "English"))
                                        .put("audiostreams", new JSONArray()
                                                .put(new JSONObject().put("index", 0).put("language", "eng").put("name", "English"))
                                                .put(new JSONObject().put("index", 1).put("language", "spa").put("name", "Spanish")));
                                out.write(new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", res)
                                        .toString().getBytes(StandardCharsets.UTF_8));
                            } else if ("Player.GetItem".equals(method)) {
                                JSONObject item = new JSONObject()
                                        .put("showtitle", "TestShow").put("season", 1).put("episode", 1).put("title", "Pilot");
                                out.write(new JSONObject().put("jsonrpc", "2.0").put("id", id)
                                        .put("result", new JSONObject().put("item", item))
                                        .toString().getBytes(StandardCharsets.UTF_8));
                            } else {
                                out.write(new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", "OK")
                                        .toString().getBytes(StandardCharsets.UTF_8));
                            }
                            out.flush();
                        }
                    } catch (Exception ignored) {
                    }
                }
            }, "kodi-mock");
            t.setDaemon(true);
            t.start();

            KodiRpc.State st = KodiRpc.query("127.0.0.1", port);
            assertNotNull(st);
            assertEquals(1, st.playerId);
            assertEquals("TestShow · S01 E01", st.displayTitle());
            assertEquals("ENG", st.subtitleBadge());
            assertEquals("ENG", st.audioBadge());
            assertEquals(2, st.subtitles.size());
            assertEquals(2, st.audioStreams.size());

            // Cycle subtitles: eng (0) -> fre (1) -> off -> eng (0)
            KodiRpc.State st2 = KodiRpc.cycleSubtitle("127.0.0.1", port, st);
            assertNotNull(st2);
            assertTrue(st2.subtitleEnabled);
            assertEquals("FRE", st2.subtitleBadge());

            KodiRpc.State st3 = KodiRpc.cycleSubtitle("127.0.0.1", port, st2);
            assertNotNull(st3);
            assertFalse(st3.subtitleEnabled);
            assertEquals("CC", st3.subtitleBadge());
            assertEquals("Off", st3.subtitleSummary());

            KodiRpc.State st4 = KodiRpc.cycleSubtitle("127.0.0.1", port, st3);
            assertNotNull(st4);
            assertTrue(st4.subtitleEnabled);
            assertEquals("ENG", st4.subtitleBadge());

            // Cycle audio: eng (0) -> spa (1) -> eng (0)
            KodiRpc.State a2 = KodiRpc.cycleAudio("127.0.0.1", port, st4);
            assertNotNull(a2);
            assertEquals("SPA", a2.audioBadge());
            KodiRpc.State a3 = KodiRpc.cycleAudio("127.0.0.1", port, a2);
            assertNotNull(a3);
            assertEquals("ENG", a3.audioBadge());

            assertTrue(seenMethods.contains("Player.SetSubtitle"));
            assertTrue(seenMethods.contains("Player.SetAudioStream"));
        }

        // Unreachable loopback port returns null cleanly without throwing.
        assertNull(KodiRpc.query("127.0.0.1", 1));
    }

    @Test
    public void anAppsNameIsNotItsNeighbours() {
        assertFalse(PlayerApps.isYoutube("com.google.android.youtube.tvkids"));
        assertFalse(PlayerApps.isYoutube("com.google.android.youtube.tvmusic"));
        assertTrue(PlayerApps.isYoutube("com.google.android.youtube.tv"));
        assertTrue(PlayerApps.needsMenu("com.retroarch.aarch64"));
        assertTrue(PlayerApps.needsMenu("com.google.android.tvlauncher"));
        assertTrue(PlayerApps.isPlayer("org.videolan.vlc.debug"));
    }
}

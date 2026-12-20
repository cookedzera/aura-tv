package app.aura.home;

import android.media.session.PlaybackState;

import java.util.Locale;

/**
 * Per-app playback profile table. Adding a new TV app is one row in {@link #TABLE}; unknown apps
 * fall back to {@link #UNKNOWN} and work from Android's {@code MediaSession} alone.
 *
 * Every override here comes from behaviour observed directly in the real app build (never guessed).
 */
final class PlayerApps {
    /** Menu opens Aura Quick Controls immediately over the app. */
    static final int MENU_AURA = 0;
    /** Menu stays the app's in browse lists; becomes Aura Quick Controls while a film plays. */
    static final int MENU_FILM = 1;
    /** Menu always stays the app's (Live TV tuners, IPTV, emulators, remote-driven browsers). */
    static final int MENU_THEIRS = 2;

    /** Video app: short clips (< 12 min) are never misclassified as songs hiding -10s/+10s seek. */
    static final int VIDEO = 1 << 0;
    /** Music, podcast or audiobook app: excluded from video Continue Watching. */
    static final int MUSIC = 1 << 1;
    /** YouTube / SmartTube / TizenTube client sharing YouTube playback & links. */
    static final int YOUTUBE = 1 << 2;
    /** Local file player with no streaming auto-next-episode at credits: never fake Next via tail seek. */
    static final int NO_TAIL_NEXT = 1 << 3;
    /** Exposes stock loopback JSON-RPC 2.0 on 127.0.0.1:9090 (Kodi). */
    static final int KODI_RPC = 1 << 4;

    /** PlaybackState.ACTION_SET_PLAYBACK_SPEED (API 31 constant, advertised since API 29). */
    private static final long ACTION_SPEED = 1L << 22;
    static final long DEFAULT_TAIL_MS = 25_000L;
    private static final String[] NONE = new String[0];

    static final class Profile {
        final String match;
        final int menu;
        final int flags;
        final long denyActions;
        final long tailMs;
        final String[] skipIds;

        Profile(String match, int menu, int flags, long denyActions, long tailMs, String... skipIds) {
            this.match = match;
            this.menu = menu;
            this.flags = flags;
            this.denyActions = denyActions;
            this.tailMs = tailMs;
            this.skipIds = skipIds != null && skipIds.length > 0 ? skipIds : NONE;
        }

        boolean isVideo() {
            return (flags & VIDEO) != 0;
        }

        boolean isMusic() {
            return (flags & MUSIC) != 0;
        }

        boolean isYoutube() {
            return (flags & YOUTUBE) != 0;
        }

        boolean noTailNext() {
            return (flags & NO_TAIL_NEXT) != 0;
        }

        boolean hasKodiRpc() {
            return (flags & KODI_RPC) != 0;
        }
    }

    static final Profile UNKNOWN = new Profile("", MENU_AURA, 0, 0L, DEFAULT_TAIL_MS);

    /**
     * Exact packages are checked before prefix/token rows, so one specific app can override a family.
     * To add an app: append one {@link Profile} row below.
     */
    static final Profile[] TABLE = {
            // --- Verified open-source & local players (observed live on AuraTV / Android TV) ---
            // Kodi 21.3 sets actions = -1L (all 64 bits) while never implementing onSetPlaybackSpeed().
            new Profile("org.xbmc.kodi", MENU_FILM, VIDEO | KODI_RPC, ACTION_SPEED, 0L),
            new Profile("org.xbmc.", MENU_FILM, VIDEO, ACTION_SPEED, 0L),
            // SmartTube 32.97 (official new + legacy package IDs): always sets ACTION_SKIP_TO_NEXT.
            new Profile("org.smarttube.stable", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("org.smarttube.beta", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("app.smarttube.fdroid", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.liskovsoft.smarttubetv", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.liskovsoft.smarttubetv.beta", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.teamsmart.videomanager.tv", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("org.smarttube", MENU_FILM, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.liskovsoft.", MENU_FILM, VIDEO, 0L, DEFAULT_TAIL_MS),
            new Profile("com.teamsmart.", MENU_FILM, VIDEO, 0L, DEFAULT_TAIL_MS),
            // VLC 3.7.1: Play/Pause/Seek/Speed all work; single-file videos have no auto-next at credits.
            new Profile("org.videolan.vlc", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            new Profile("org.videolan.", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            // Just Player 0.220: Media3 Play/Pause/Seek/Speed work; single-file player (no tail Next).
            new Profile("com.brouken.player", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            new Profile("com.brouken.", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            // Nova Video Player 6.6.14: Play/Pause/Stop only (actions=515, position=-1).
            new Profile("org.courville.nova", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            new Profile("org.courville.", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            // Other local/self-hosted players (keep Menu in browse lists, Aura during playback).
            new Profile("org.jellyfin.", MENU_FILM, VIDEO, 0L, DEFAULT_TAIL_MS),
            new Profile("com.mxtech.", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),
            new Profile("is.xyz.mpv", MENU_FILM, VIDEO | NO_TAIL_NEXT, 0L, 0L),

            // --- Streaming apps verified in Aura builds & Rounds 1-2 ---
            new Profile("com.google.android.youtube.tv", MENU_AURA, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.amazon.firetv.youtube", MENU_AURA, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("io.gh.reisxd.tizentube.cobalt", MENU_AURA, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("com.ycngmn.nobook", MENU_AURA, VIDEO | YOUTUBE, 0L, DEFAULT_TAIL_MS),
            new Profile("in.startv.hotstar", MENU_AURA, VIDEO, 0L, 1_500L, "skip_intro", "skip_recap", "next_content"),
            new Profile("com.sonyliv", MENU_AURA, VIDEO, 0L, 1_500L, "btnSkipIntro", "next_episode_btn"),
            new Profile("com.stremio.one", MENU_AURA, VIDEO, 0L, 1_500L),

            // --- Music, podcast & audiobook apps ---
            new Profile("com.spotify.tv.android", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.spotify.music", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.google.android.youtube.tvmusic", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.amazon.mp3", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.apple.android.music", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.jio.media.jiobeats", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.gaana", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.bsbportal.music", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.pandora.android", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.deezer.android.tv", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.aspiro.tidal", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.soundcloud.android", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.audible.application", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.amazon.kindle", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("tunein.player", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.google.android.apps.podcasts", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),
            new Profile("com.pocketcasts.android", MENU_AURA, MUSIC, 0L, DEFAULT_TAIL_MS),

            // --- Live TV, IPTV, emulators & browsers: Menu always stays theirs ---
            new Profile("ar.tvplayer.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.retroarch", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("org.ppsspp.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("org.dolphinemu.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.phlox.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("org.mozilla.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.cloudmosa.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.android.tv", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.google.android.tv", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.google.android.videos.live", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.mediatek.wwtv.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.droidlogic.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("com.realtek.", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            // Generic keyword fallbacks (kept last so exact rows win).
            new Profile("kodi", MENU_FILM, VIDEO, ACTION_SPEED, 0L),
            new Profile("tivimate", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("iptv", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("livetv", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("tvcenter", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("tvplayer", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
            new Profile("emulator", MENU_THEIRS, 0, 0L, DEFAULT_TAIL_MS),
    };

    private PlayerApps() { }

    /** Profile for {@code pkg}, or {@link #UNKNOWN} so unknown apps work from MediaSession alone. */
    static Profile of(String pkg) {
        if (pkg == null || pkg.isEmpty()) return UNKNOWN;
        String p = pkg.toLowerCase(Locale.ROOT);
        for (Profile r : TABLE) {
            if (p.equals(r.match)) return r;
        }
        for (Profile r : TABLE) if (family(p, r)) return r;
        return UNKNOWN;
    }

    /**
     * A word anywhere in the name, or a name's beginning. An app's whole name (a row that does more than
     * leave Menu alone) covers its own variants only: YouTube's isn't YouTube Kids' ("…youtube.tvkids").
     */
    private static boolean family(String p, Profile r) {
        if (r.match.indexOf('.') < 0) return p.contains(r.match);
        if (!p.startsWith(r.match)) return false;
        return r.menu == MENU_THEIRS || r.match.endsWith(".") || p.charAt(r.match.length()) == '.';
    }

    static boolean isPlayer(String pkg) {
        return pkg != null && of(pkg).menu == MENU_FILM;
    }

    static boolean needsMenu(String pkg) {
        return pkg == null || of(pkg).menu != MENU_AURA;
    }

    static boolean isYoutube(String pkg) {
        return of(pkg).isYoutube();
    }

    static boolean isSmartTube(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.ROOT);
        return p.startsWith("org.smarttube") || p.startsWith("com.liskovsoft.smarttubetv")
                || p.equals("app.smarttube.fdroid") || p.equals("com.teamsmart.videomanager.tv");
    }

    static boolean isMusic(String pkg) {
        return of(pkg).isMusic();
    }

    static long tailMs(String pkg) {
        long t = of(pkg).tailMs;
        return t > 0L ? t : DEFAULT_TAIL_MS;
    }

    static String[] skipIds(String pkg) {
        return of(pkg).skipIds;
    }

    /** Dummy artist/album strings emitted by players like VLC on untagged local video files. */
    static boolean isPlaceholderMeta(String s) {
        if (s == null) return true;
        String t = s.trim().toLowerCase(Locale.ROOT);
        return t.isEmpty() || "unknown album".equals(t) || "unknown artist".equals(t)
                || "<unknown>".equals(t) || "unknown".equals(t) || "null".equals(t);
    }

    /** SmartTube 32.97 sets TITLE="OK" when launched via an external ACTION_VIEW deep link. */
    static boolean isPlaceholderTitle(String pkg, String title) {
        if (title == null) return true;
        String t = title.trim();
        return t.isEmpty() || isSmartTube(pkg) && "OK".equalsIgnoreCase(t);
    }

    /** Mask out falsely advertised actions (e.g. Kodi 21.3's actions = -1L claiming speed). */
    static long effectiveActions(String pkg, PlaybackState st) {
        return st == null ? 0L : (st.getActions() & ~of(pkg).denyActions);
    }
}

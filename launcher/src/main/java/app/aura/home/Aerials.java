package app.aura.home;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Apple's aerial videos for Music scenes: the list (assets/aerials.json, taken from Aerial for
 * Windows, MIT licence) and which one plays next. Each streams from Apple's own server as it plays;
 * nothing is saved on the TV.
 */
final class Aerials {
    /** The kinds a scene can keep to; "mix" is any of them. */
    static final String[] KINDS = {"mix", "landscape", "cityscape", "space", "underwater"};
    static final int[] KIND_NAMES = {R.string.scene_mix, R.string.scene_landscapes, R.string.scene_cities,
            R.string.scene_space, R.string.scene_underwater};

    static final class Video {
        final String label, kind, time, url, hevc, hevc4k;

        Video(String label, String kind, String time, String url, String hevc) {
            this(label, kind, time, url, hevc, null);
        }

        Video(String label, String kind, String time, String url, String hevc, String hevc4k) {
            this.label = label;
            this.kind = kind;
            this.time = time;
            this.url = url;
            this.hevc = hevc;
            this.hevc4k = hevc4k;
        }

        /** The copy to stream: HEVC (a third smaller, so it starts sooner) where the TV decodes it in hardware. */
        String stream() {
            return usesHevc() ? hevc : url;
        }

        /** On non-Light 4K displays with hardware 4K HEVC decoding, prefers the optional 4K stream. */
        String stream(Context c) {
            return usesHevc4k(c) ? hevc4k : stream();
        }

        boolean usesHevc() {
            return hevc != null && !hevcFailed && hevcInHardware();
        }

        boolean usesHevc4k(Context c) {
            if (hevc4k == null || hevcFailed || hevc4kFailed || !Perf.physical4k(c)) return false;
            return hevc4kInHardware();
        }
    }

    private static List<Video> all;
    private static volatile boolean hevcFailed, hevc4kFailed;

    static void disableHevc() {
        hevcFailed = true;
    }

    static void disableHevc4k() {
        hevc4kFailed = true;
    }

    private static boolean trustedUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        try {
            String host = android.net.Uri.parse(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(java.util.Locale.ROOT);
            // every flyover in aerials.json is Apple's own: nothing else is let through
            return "sylvan.apple.com".equals(host);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Aerials() { }

    static synchronized List<Video> all(Context c) {
        if (all != null) return all;
        List<Video> out = new ArrayList<>();
        try (InputStream in = c.getAssets().open("aerials.json")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            JSONArray list = new JSONObject(new String(b.toByteArray(), StandardCharsets.UTF_8)).getJSONArray("videos");
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                String url = o.optString("url");
                // trusted standard-TLS HTTPS hosts only
                String hevc = o.isNull("hevc") ? null : o.optString("hevc", null);
                if (!trustedUrl(hevc)) hevc = null;
                String hevc4k = o.isNull("hevc4k") ? null : o.optString("hevc4k", null);
                if (!trustedUrl(hevc4k)) hevc4k = null;
                if (trustedUrl(url)) {
                    out.add(new Video(o.optString("label"), o.optString("type"), o.optString("time"), url, hevc, hevc4k));
                }
            }
        } catch (Exception e) {
            Trouble.caught("aerial list", e);
        }
        all = Collections.unmodifiableList(out);
        return all;
    }

    private static Boolean hevc, hevc4k;

    /** Pre-loads the video list and hardware HEVC capabilities off the main thread so screensaver/aerial entry never stalls UI. */
    static void warm(Context c) {
        if (c == null) return;
        all(c);
        probeHevc();
    }

    /** Single MediaCodecList binder scan populating both 1080p and 4K hardware HEVC flags. */
    private static synchronized void probeHevc() {
        if (hevc != null && hevc4k != null) return;
        boolean found = false, found4k = false;
        try {
            for (android.media.MediaCodecInfo info : new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.isEncoder()) continue;
                String n = info.getName().toLowerCase(java.util.Locale.ROOT);
                if (n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.")) continue;
                if (android.os.Build.VERSION.SDK_INT >= 29 && !info.isHardwareAccelerated()) continue;
                for (String t : info.getSupportedTypes()) {
                    if (!"video/hevc".equalsIgnoreCase(t)) continue;
                    // Apple's HEVC copies are 1920x1080 at 24 frames (read from the files themselves, despite
                    // "2K" in their names): a decoder that can't play that size keeps to the H.264 copies
                    android.media.MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(t);
                    android.media.MediaCodecInfo.VideoCapabilities vc = caps != null ? caps.getVideoCapabilities() : null;
                    if (vc == null || vc.areSizeAndRateSupported(1920, 1080, 24)) found = true;
                    if (vc != null && vc.areSizeAndRateSupported(3840, 2160, 30)) found4k = true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        hevc = found;
        hevc4k = found4k;
    }

    /**
     * Whether a hardware decoder plays HEVC here. Android's own software decoders are left out: one
     * would play it, but on the TV's processor, which is exactly the load scenes are meant to spare.
     */
    static synchronized boolean hevcInHardware() {
        if (hevc == null) probeHevc();
        return hevc;
    }

    /** Whether a hardware decoder handles 4K HEVC (3840x2160 at 30 fps) without falling back to software. */
    static synchronized boolean hevc4kInHardware() {
        if (hevc4k == null) probeHevc();
        return hevc4k;
    }

    /** The kind kept to (Settings, or left and right on the player), "mix" when it's unknown. */
    static String kind(Context c) {
        String k = Prefs.of(c).getString(Prefs.SCENE_KIND, "mix");
        for (String s : KINDS) if (s.equals(k)) return k;
        return "mix";
    }

    /**
     * A video of {@code kind} whose light suits the sky outside (a night flight after dark), never
     * the one just shown; any of the kind when none suits; null when the kind has none at all.
     */
    static Video pick(List<Video> list, String kind, Sun.Phase phase, String lastUrl, Random rnd) {
        List<Video> suits = new ArrayList<>(), any = new ArrayList<>();
        for (Video v : list) {
            if (!"mix".equals(kind) && !v.kind.equals(kind)) continue;
            if (v.url.equals(lastUrl)) continue;
            any.add(v);
            if (Sun.suits(mood(v.time), phase)) suits.add(v);
        }
        List<Video> from = !suits.isEmpty() ? suits : any;
        return from.isEmpty() ? null : from.get(rnd.nextInt(from.size()));
    }

    /** Apple's "twilight" is the photographs' golden hour. */
    private static String mood(String time) {
        return "twilight".equals(time) ? "golden" : time;
    }
}

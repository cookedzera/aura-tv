package app.aura.home;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Updates from the project's GitHub Releases: check the latest, show its notes, and stream the
 * APK straight into Android's package installer, which asks you to confirm. Nothing runs in the
 * background; it only checks when you open Updates.
 */
final class Updater {
    private static final String LATEST = "https://api.github.com/repos/cookedzera/aura-tv/releases/latest";
    private static final String UA = "AuraTV-updater (https://github.com/cookedzera/aura-tv)";

    static final class Release {
        final String version, notes, apk;
        final long size;
        /** The APK's SHA-256 as GitHub publishes it (lower-case hex), or null when it gives none. */
        String sha256;

        Release(String version, String notes, String apk, long size) {
            this.version = version;
            this.notes = notes;
            this.apk = apk;
            this.size = size;
        }
    }

    /** When the installer last answered (elapsed time), and why it refused, if it did: Settings reads both. */
    static volatile long answeredAt;
    static volatile String refused;

    interface Progress {
        void onProgress(long done, long total);
    }

    private Updater() { }

    /** The latest release with an APK attached, or null if there's none (call off the main thread). */
    static Release latest() throws IOException, JSONException {
        HttpURLConnection con = open(LATEST);
        con.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            JSONObject r = new JSONObject(new String(b.toByteArray(), StandardCharsets.UTF_8));
            JSONArray assets = r.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").endsWith(".apk")) {
                    Release rel = new Release(r.optString("tag_name").replaceFirst("^[vV]", ""), plain(r.optString("body")),
                            a.optString("browser_download_url"), a.optLong("size"));
                    String digest = a.optString("digest", "");
                    if (digest.startsWith("sha256:") && digest.length() == 71) rel.sha256 = digest.substring(7).toLowerCase(java.util.Locale.ROOT);
                    return rel;
                }
            }
            return null;
        } finally {
            con.disconnect();
        }
    }

    /** True when {@code remote} is a later dotted version than {@code local} (7.10 is after 7.9). */
    static boolean newer(String remote, String local) {
        String[] a = remote.split("\\."), b = local.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? num(a[i]) : 0, y = i < b.length ? num(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    // ---- noticing a new version ----------------------------------------------------------------

    /**
     * From the daily background job: remember the newest version on GitHub, so home can point it
     * out. One small request at most every few hours; never downloads anything by itself.
     */
    static void notice(Context c) {
        try {
            Release r = latest();
            if (r != null) Prefs.device(c).edit().putString("update_ver", r.version).apply();
        } catch (Exception ignored) {
            // offline or rate-limited: the next run tries again
        }
    }

    /** The newer version waiting on GitHub, or null when Aura is up to date. */
    static String pending(Context c) {
        String v = Prefs.device(c).getString("update_ver", null);
        return v != null && newer(v, installed(c)) ? v : null;
    }

    /** The red dot shows until you've opened Updates for this version. */
    static boolean unseen(Context c) {
        String v = pending(c);
        return v != null && !v.equals(Prefs.device(c).getString("update_seen", ""));
    }

    static void seen(Context c) {
        String v = pending(c);
        if (v != null) Prefs.device(c).edit().putString("update_seen", v).apply();
    }

    /** The one-time message: true the first time for each new version, then never again. */
    static boolean tellOnce(Context c) {
        String v = pending(c);
        if (v == null || v.equals(Prefs.device(c).getString("update_told", ""))) return false;
        Prefs.device(c).edit().putString("update_told", v).apply();
        return true;
    }

    /** Installed and never updated: the first install and the last one are the same moment. False when Android can't say. */
    static boolean justInstalled(Context c) {
        try {
            android.content.pm.PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return p.firstInstallTime == p.lastUpdateTime;
        } catch (Exception e) {
            return false;
        }
    }

    static String installed(Context c) {
        try {
            String version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return version == null || version.isEmpty() ? "0" : version;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Whether Android lets Aura hand it an APK (Install unknown apps, granted at setup). */
    static boolean allowed(Context c) {
        // before Android 8 installing came under one TV-wide switch, and Android's installer asks either way
        return android.os.Build.VERSION.SDK_INT < 26 || c.getPackageManager().canRequestPackageInstalls();
    }

    /** Downloads the release into an install session and commits it; Android then asks to confirm. */
    static void install(Context c, Release r, Progress p) throws IOException {
        HttpURLConnection con = open(r.apk);
        try (InputStream in = con.getInputStream()) {
            long len = android.os.Build.VERSION.SDK_INT >= 24 ? con.getContentLengthLong() : con.getContentLength();
            long total = len > 0 ? len : r.size;
            stream(c, in, total, c.getPackageName(), r.sha256, p);
        } finally {
            con.disconnect();
        }
    }

    /**
     * Streams an APK into an install session and commits it; Android then shows its own confirm
     * screen. {@code pkg} pins the session to one app (Aura's own updates), or null for any app,
     * such as one sent from a phone. Nothing is written to storage first.
     */
    static void stream(Context c, InputStream in, long total, String pkg, Progress p) throws IOException {
        stream(c, in, total, pkg, null, p);
    }

    /**
     * As above; with {@code sha256}, the bytes are checked against it as they pass, and a download
     * that doesn't match (cut, or changed on the way) never reaches the installer.
     */
    static void stream(Context c, InputStream in, long total, String pkg, String sha256, Progress p) throws IOException {
        java.security.MessageDigest md = null;
        if (sha256 != null) {
            try {
                md = java.security.MessageDigest.getInstance("SHA-256");
            } catch (java.security.NoSuchAlgorithmException ignored) {
            }
        }
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        // a session left behind by an earlier try that died part-way holds its space in the TV's
        // storage until it's abandoned; a new install takes the place of anything older anyway
        try {
            for (PackageInstaller.SessionInfo old : pi.getMySessions()) {
                try {
                    pi.abandonSession(old.getSessionId());
                } catch (RuntimeException ignored) {
                }
            }
        } catch (RuntimeException ignored) {
        }
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (pkg != null) params.setAppPackageName(pkg);
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream out = s.openWrite("app.apk", 0, total > 0 ? total : -1)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                while (total <= 0 || done < total) {
                    int n = in.read(buf, 0, total > 0 ? (int) Math.min(buf.length, total - done) : buf.length);
                    if (n < 0) {
                        if (total > 0) throw new IOException("cut short");
                        break;
                    }
                    out.write(buf, 0, n);
                    if (md != null) md.update(buf, 0, n);
                    done += n;
                    p.onProgress(done, total);
                }
                // more coming than the release said: the size was wrong, and a cut-down APK mustn't be installed
                if (total > 0 && in.read() != -1) throw new IOException("longer than the release says");
                s.fsync(out);
            }
            if (md != null && !hex(md.digest()).equals(sha256)) throw new IOException("the download doesn't match the release (damaged on the way)");
            answeredAt = 0;
            refused = null;
            // PackageInstaller fills in status and the user-confirmation intent.
            // Restrict that mutable callback to our private result receiver.
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Done.class), flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            try {
                pi.abandonSession(id);
            } catch (RuntimeException ignored) {
            }
            throw e;
        }
    }

    /** The installer's answer: show its confirmation screen, or say why it failed. */
    /** Android's "Install?" for an app that arrived while Aura was behind another app. */
    private static volatile Intent pending;

    /** Shows a waiting "Install?" now that Aura is on screen again. */
    static void confirmPending(Context c) {
        Intent i = pending;
        pending = null;
        if (i == null) return;
        try {
            c.startActivity(i);
        } catch (RuntimeException ignored) {
        }
    }

    public static final class Done extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            answeredAt = android.os.SystemClock.elapsedRealtime();
            // every answer is kept: "it wouldn't install" then says why (Settings → Problem reports)
            Trouble.note("INSTALLER", "status " + status + " (" + statusName(status) + ")"
                    + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) != null ? ": " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) : "")
                    + (i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) != null ? " for " + i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) : ""));
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm == null) return;
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // Android won't show it while Aura is behind another app: kept for when Aura is back
                android.app.ActivityManager.RunningAppProcessInfo me = new android.app.ActivityManager.RunningAppProcessInfo();
                android.app.ActivityManager.getMyMemoryState(me);
                if (me.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                    pending = confirm;
                    return;
                }
                try {
                    c.startActivity(confirm);
                } catch (RuntimeException e) {
                    pending = confirm;
                }
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                String why = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                // a build signed with someone else's key can't replace this one
                boolean key = why != null && why.toUpperCase(java.util.Locale.ROOT).contains("SIGNATURE");
                boolean cancelled = status == PackageInstaller.STATUS_FAILURE_ABORTED;
                if (!cancelled) refused = key ? c.getString(R.string.signed_with_a_different_key_than_aura) : why != null ? why : statusName(status);
                if (!cancelled) Toast.makeText(c, key ? c.getString(R.string.signed_with_a_different_key)
                        : why != null ? c.getString(R.string.it_didnt_install_why, why) : c.getString(R.string.it_didnt_install), Toast.LENGTH_LONG).show();
            }
        }
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(java.util.Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    private static String statusName(int status) {
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION: return "asking to confirm";
            case PackageInstaller.STATUS_SUCCESS: return "installed";
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "cancelled";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "blocked";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "conflict";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "incompatible";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "invalid";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "no space";
            default: return "failed";
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestProperty("User-Agent", UA);
        con.setConnectTimeout(15_000);
        con.setReadTimeout(30_000);
        con.setInstanceFollowRedirects(true);
        return con;
    }

    /**
     * Release notes as plain lines: Markdown's markers taken off. Only what comes before a "---"
     * line is for the TV; the rest (how to install, the fine print) stays on GitHub.
     */
    private static String plain(String md) {
        int cut = md.indexOf("\n---");
        if (cut >= 0) md = md.substring(0, cut);
        return md.replaceAll("(?m)^#+\\s*", "").replaceAll("\\*\\*|__|`", "")
                // *italic*, but never a "* " bullet
                .replaceAll("(?<!\\w)\\*(?!\\s)([^*\\n]+?)\\*", "$1")
                .replaceAll("(?m)^\\s*[-*]\\s+", "·  ")
                .replaceAll("\\[([^]]+)]\\([^)]+\\)", "$1").replaceAll("\\r", "").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

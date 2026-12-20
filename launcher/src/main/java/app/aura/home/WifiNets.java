package app.aura.home;

import android.net.wifi.ScanResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Wi-Fi networks in reach. One scan misses some (a 5 GHz network is only heard if it happens to
 * speak while the radio listens), so a network stays for two minutes after it was last heard, and a
 * signal that only wavers doesn't move its row.
 */
final class WifiNets {
    static final long KEEP_MS = 120_000L;
    /** A change in signal smaller than this, in dB, is the air and not the network. */
    private static final int WAVER = 7;

    static final class Net {
        String ssid, caps;
        int level, rssi = Integer.MIN_VALUE, freq, configId = -1;
        boolean connected;
        /** Only its name is known (read from the Wi-Fi report): not its signal, nor whether it's locked. */
        boolean nameOnly;
        private long heard;

        boolean open() {
            return !nameOnly && (caps == null
                    || !(caps.contains("WEP") || caps.contains("PSK") || caps.contains("SAE") || caps.contains("EAP")));
        }
    }

    private final Map<String, Net> kept = new HashMap<>();

    static int levelOf(int rssi) {
        if (rssi >= -55) return 3;
        if (rssi >= -68) return 2;
        if (rssi >= -80) return 1;
        return 0;
    }

    /** What Android heard, at {@code now} (elapsed time). */
    void hear(List<ScanResult> found, long now) {
        Map<String, Net> fresh = new HashMap<>();
        for (ScanResult r : found) {
            if (r != null) strongest(fresh, r.SSID, r.level, r.frequency, r.capabilities);
        }
        merge(fresh, now);
    }

    /** What a report said, where Android keeps the scan itself from apps. */
    void hear(Report report, long now) {
        merge(new HashMap<>(report.nets), now);
    }

    private static void strongest(Map<String, Net> in, String ssid, int rssi, int freq, String caps) {
        if (ssid == null || ssid.trim().isEmpty()) return;
        Net n = in.get(ssid);
        if (n == null || n.nameOnly) {
            n = new Net();
            n.ssid = ssid;
            in.put(ssid, n);
        } else if (rssi < n.rssi || (rssi == n.rssi && freq <= n.freq)) {
            return;
        }
        n.rssi = rssi;
        n.level = levelOf(rssi);
        n.freq = freq;
        n.caps = caps;
    }

    private void merge(Map<String, Net> fresh, long now) {
        for (Net f : fresh.values()) {
            Net k = kept.get(f.ssid);
            // a name alone says less than what's already known
            if (k != null && !k.nameOnly && f.nameOnly) {
                k.heard = now;
                continue;
            }
            if (k != null && !k.nameOnly && Math.abs(k.rssi - f.rssi) < WAVER) {
                k.caps = f.caps;
                k.heard = now;
                continue;
            }
            f.heard = now;
            kept.put(f.ssid, f);
        }
        for (Iterator<Net> i = kept.values().iterator(); i.hasNext(); ) {
            if (now - i.next().heard > KEEP_MS) i.remove();
        }
    }

    /** The networks in reach by name, fresh copies to mark as saved or connected. */
    Map<String, Net> inReach() {
        Map<String, Net> out = new HashMap<>();
        for (Net k : kept.values()) {
            Net n = new Net();
            n.ssid = k.ssid;
            n.caps = k.caps;
            n.level = k.level;
            n.rssi = k.rssi;
            n.freq = k.freq;
            n.nameOnly = k.nameOnly;
            out.put(n.ssid, n);
        }
        return out;
    }

    void clear() {
        kept.clear();
    }

    /** The one the TV is on, then the saved ones, then the strongest. */
    static List<Net> sorted(Map<String, Net> nets) {
        List<Net> out = new ArrayList<>(nets.values());
        Collections.sort(out, (x, y) -> {
            if (x.connected != y.connected) return x.connected ? -1 : 1;
            if ((x.configId >= 0) != (y.configId >= 0)) return x.configId >= 0 ? -1 : 1;
            int a = x.nameOnly ? -1 : x.level, b = y.nameOnly ? -1 : y.level;
            return a != b ? b - a : x.ssid.compareToIgnoreCase(y.ssid);
        });
        return out;
    }

    /**
     * The networks as the system's own reports tell them, for a TV whose location is off: Android then
     * keeps scans from apps. The Wi-Fi report (DUMP, granted at setup) has their names and the saved
     * networks; the scanner's, read over Aura's own debugging link, has the signal and the lock too.
     */
    static final class Report {
        private static final Pattern SAVED = Pattern.compile("^[*\\-\\s]*ID: (\\d+) SSID: \"(.*?)\" (?:PROVIDER-NAME|BSSID):");
        private static final Pattern SCORE = Pattern.compile("^\\s+\"(.*)\"(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}: -?\\d+\\s*$");
        // BSSID, frequency, signal (with each radio chain's after it on some), age, the name padded to 32, flags
        private static final Pattern HEARD = Pattern.compile(
                "^\\s*(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}\\s+(\\d+)\\s+(-\\d+)\\S*\\s+(\\S+)\\s{4}(.{32,}?)\\s{2}(\\[.*)$");

        final Map<String, Net> nets = new HashMap<>();
        final Map<String, Integer> saved = new HashMap<>();
        /** How many seconds ago the last of them was heard; only the scanner's report says. */
        float youngest = Float.MAX_VALUE;
        private boolean scores, heard;

        void take(String line) {
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.startsWith("Latest ")) {
                heard = line.startsWith("Latest scan results");
                return;
            }
            if (line.contains("Network scores for latest ScanResults")) {
                scores = true;
                return;
            }
            if (heard) {
                Matcher m = HEARD.matcher(line);
                if (m.find()) {
                    strongest(nets, trimEnd(m.group(4)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)), m.group(5).trim());
                    try {
                        youngest = Math.min(youngest, Float.parseFloat(m.group(3)));
                    } catch (NumberFormatException ignored) {
                        // ">1000.0", or "___?___" where it isn't known
                    }
                }
                return;
            }
            if (scores) {
                Matcher m = SCORE.matcher(line);
                if (!m.find()) {
                    scores = false;
                } else if (!m.group(1).trim().isEmpty() && !nets.containsKey(m.group(1))) {
                    Net n = new Net();
                    n.ssid = m.group(1);
                    n.nameOnly = true;
                    nets.put(n.ssid, n);
                }
                return;
            }
            if (line.contains("SSID: \"")) {
                Matcher m = SAVED.matcher(line);
                if (m.find()) saved.put(m.group(2), Integer.parseInt(m.group(1)));
            }
        }

        private static String trimEnd(String s) {
            int end = s.length();
            while (end > 0 && s.charAt(end - 1) == ' ') end--;
            return s.substring(0, end);
        }
    }
}

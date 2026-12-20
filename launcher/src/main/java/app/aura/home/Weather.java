package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The weather where the TV is, with no account or key: the place from the connection's IP
 * (three lookups that must agree, checked once a day, or a city chosen in Settings), the weather from Open-Meteo (checked
 * at most hourly, only while the home screen is in use). The same coordinates make Sky Sync's
 * sunrise and sunset exact for that city instead of the time zone's estimate.
 */
final class Weather {
    static final class Now {
        final int temp, code;
        final boolean day;
        final String city;

        Now(int temp, int code, boolean day, String city) {
            this.temp = temp;
            this.code = code;
            this.day = day;
            this.city = city;
        }

        /** A word for the sky, e.g. "Clear", "Light rain". */
        String condition() {
            return Weather.condition(code, day);
        }

        /** The matching line icon. */
        int icon() {
            return Weather.icon(code, day);
        }
    }

    /** One day ahead: its date (midnight, local), the sky, the high and low, and the chance of rain. */
    static final class Day {
        final long date;
        final int code, max, min, rain;

        Day(long date, int code, int max, int min, int rain) {
            this.date = date;
            this.code = code;
            this.max = max;
            this.min = min;
            this.rain = rain;
        }
    }

    /** One hour ahead. */
    static final class Hour {
        final long time;
        final int code, temp, rain;
        final boolean day;

        Hour(long time, int code, int temp, int rain, boolean day) {
            this.time = time;
            this.code = code;
            this.temp = temp;
            this.rain = rain;
            this.day = day;
        }
    }

    /** What the weather card shows when opened: how it feels now, the next hours, the week. */
    static final class Forecast {
        int feels = Integer.MIN_VALUE, humidity = -1, wind = -1;
        final java.util.List<Day> days = new java.util.ArrayList<>();
        final java.util.List<Hour> hours = new java.util.ArrayList<>();
    }

    /** The last forecast, read from what the last refresh kept; null before the first. */
    private static Forecast cached;
    private static String cachedJson, cachedTz;
    private static long cachedHour = -1;
    private static long cachedOffsetMs;
    private static boolean cachedHasOffset;

    static synchronized Forecast forecast(Context c) {
        String json = prefs(c).getString("wx_json", null);
        if (json == null) return null;
        long sys = System.currentTimeMillis();
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        String tzId = tz.getID();
        long tzOff = tz.getOffset(sys);
        if (cached != null && json.equals(cachedJson) && tzId.equals(cachedTz)) {
            long offMs = cachedHasOffset ? cachedOffsetMs : tzOff;
            if ((sys + offMs) / 3_600_000L == cachedHour) return cached;
        }
        Forecast f = new Forecast();
        long hNow;
        boolean hasOff;
        long offMs;
        try {
            JSONObject o = new JSONObject(json);
            JSONObject cur = o.optJSONObject("current");
            if (cur != null) {
                // a station can answer null for one reading; that's one reading missing, not the whole forecast
                if (!cur.isNull("apparent_temperature")) f.feels = (int) Math.round(cur.getDouble("apparent_temperature"));
                f.humidity = cur.optInt("relative_humidity_2m", -1);
                if (!cur.isNull("wind_speed_10m")) f.wind = (int) Math.round(cur.getDouble("wind_speed_10m"));
            }
            java.text.SimpleDateFormat day = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT),
                    hour = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.ROOT);
            // the times are the place's own (timezone=auto), the same as the TV's for a TV at home
            JSONObject d = o.optJSONObject("daily");
            if (d != null) {
                org.json.JSONArray t = d.getJSONArray("time");
                for (int i = 0; i < t.length(); i++) {
                    double hi = d.getJSONArray("temperature_2m_max").optDouble(i), lo = d.getJSONArray("temperature_2m_min").optDouble(i);
                    // a day with no temperatures would show as 0°: left out instead
                    if (Double.isNaN(hi) || Double.isNaN(lo)) continue;
                    f.days.add(new Day(day.parse(t.getString(i)).getTime(), d.getJSONArray("weather_code").optInt(i),
                            (int) Math.round(hi), (int) Math.round(lo),
                            d.getJSONArray("precipitation_probability_max").optInt(i, 0)));
                }
            }
            JSONObject h = o.optJSONObject("hourly");
            hasOff = o.has("utc_offset_seconds");
            offMs = hasOff ? o.optInt("utc_offset_seconds") * 1000L : tzOff;
            long shift = hasOff ? offMs - tzOff : 0L;
            // local hour in the forecast's timezone so half-hour zones (e.g. IST UTC+5:30) roll over at :00
            hNow = (sys + offMs) / 3_600_000L;
            long now = sys + shift - 3_599_000L;
            if (h != null) {
                org.json.JSONArray t = h.getJSONArray("time");
                for (int i = 0; i < t.length() && f.hours.size() < 8; i++) {
                    long at = hour.parse(t.getString(i)).getTime();
                    double temp = h.getJSONArray("temperature_2m").optDouble(i);
                    if (at < now || Double.isNaN(temp)) continue;
                    f.hours.add(new Hour(at, h.getJSONArray("weather_code").optInt(i), (int) Math.round(temp),
                            h.getJSONArray("precipitation_probability").optInt(i, 0), h.getJSONArray("is_day").optInt(i, 1) == 1));
                }
            }
        } catch (org.json.JSONException | java.text.ParseException | RuntimeException e) {
            return null;
        }
        cached = f;
        cachedJson = json;
        cachedTz = tzId;
        cachedHour = hNow;
        cachedHasOffset = hasOff;
        cachedOffsetMs = offMs;
        return f;
    }

    static String condition(int code, boolean day) {
        if (code == 0) return Words.get(day ? R.string.wx_sunny : R.string.wx_clear);
        if (code <= 2) return Words.get(R.string.wx_partly_cloudy);
        if (code == 3) return Words.get(R.string.wx_cloudy);
        if (code == 45 || code == 48) return Words.get(R.string.wx_fog);
        if (code <= 57) return Words.get(R.string.wx_drizzle);
        if (code <= 67) return Words.get(code <= 61 ? R.string.wx_light_rain : R.string.wx_rain);
        if (code <= 77) return Words.get(R.string.wx_snow);
        if (code <= 82) return Words.get(R.string.wx_showers);
        if (code <= 86) return Words.get(R.string.wx_snow_showers);
        return Words.get(R.string.wx_thunderstorm);
    }

    static int icon(int code, boolean day) {
        if (code == 0) return day ? R.drawable.ic_w_sun : R.drawable.ic_moon;
        if (code <= 2) return day ? R.drawable.ic_w_partly : R.drawable.ic_w_cloud;
        if (code == 3) return R.drawable.ic_w_cloud;
        if (code == 45 || code == 48) return R.drawable.ic_w_fog;
        if (code <= 67 || (code >= 80 && code <= 82)) return R.drawable.ic_w_rain;
        if (code <= 86) return R.drawable.ic_w_snow;
        return R.drawable.ic_w_storm;
    }

    /** Fahrenheit and miles an hour where those are what people use: the US and a few others. */
    /** Settings → Temperature: "auto" (by the TV's country), "c" or "f". Shared by every profile on the TV. */
    static final String UNIT = "wx_unit";
    static final String[] UNITS = {"auto", "c", "f"};

    static String unit(Context c) {
        String u = prefs(c).getString(UNIT, "auto");
        return java.util.Arrays.asList(UNITS).contains(u) ? u : "auto";
    }

    /** Fahrenheit (and mph) when chosen, or, on Auto, in the countries that use it. */
    static boolean fahrenheit(Context c) {
        String u = unit(c);
        if (!u.equals("auto")) return u.equals("f");
        switch (Locale.getDefault().getCountry()) {
            case "US": case "LR": case "MM": case "BS": case "BZ": case "KY": case "PW": case "FM": case "MH":
                return true;
            default:
                return false;
        }
    }

    /** Whether the cached weather payload was fetched in Fahrenheit (falling back to current unit). */
    static boolean cachedFahrenheit(Context c) {
        return Prefs.device(c).getBoolean("wx_f", fahrenheit(c));
    }

    private static final String UA = "AuraTV/8.0 (open-source Android TV home screen)";
    private static final long PLACE_MS = 24 * 3_600_000L, WEATHER_MS = 50 * 60_000L;
    private static volatile long geoRetryAfterMs;
    private static volatile long geoBackoffMs = 5 * 60_000L;

    private Weather() { }

    private static SharedPreferences prefs(Context c) {
        return Prefs.device(c);
    }

    /**
     * The country this TV is in, as two capital letters, or "": from the same lookup that finds the
     * weather's city, else the TV's time zone for the commonest cases, else its locale.
     */
    static String country(Context c) {
        String cc = prefs(c).getString("geo_country", "");
        if (cc.length() == 2) return cc.toUpperCase(Locale.ROOT);
        String tz = java.util.TimeZone.getDefault().getID();
        if (tz.equals("Asia/Kolkata") || tz.equals("Asia/Calcutta")) return "IN";
        String loc = Locale.getDefault().getCountry();
        return loc.length() == 2 ? loc.toUpperCase(Locale.ROOT) : "";
    }

    /** Profile visibility applies even when another profile has a cached reading. */
    static Now visible(Context c) {
        return Prefs.on(c, Prefs.WEATHER) ? now(c) : null;
    }

    /** Converts a temperature between °C and °F when the cached unit differs from the active unit. */
    static int convertTemp(int t, boolean fromF, boolean toF) {
        if (fromF == toF) return t;
        return toF ? (int) Math.round(t * 9.0 / 5.0 + 32.0) : (int) Math.round((t - 32.0) * 5.0 / 9.0);
    }

    /** The last reading, in the user's chosen unit, or null before the first one. */
    static Now now(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("wx_temp")) return null;
        int raw = p.getInt("wx_temp", 0);
        int temp = convertTemp(raw, cachedFahrenheit(c), fahrenheit(c));
        return new Now(temp, p.getInt("wx_code", 0), p.getBoolean("wx_day", true), p.getString("wx_city", ""));
    }

    /** Hands Sun the saved coordinates, if there are any yet. */
    static void placeSun(Context c) {
        SharedPreferences p = prefs(c);
        float lat = p.getFloat("geo_lat", Float.NaN), lon = p.getFloat("geo_lon", Float.NaN);
        if (!Float.isNaN(lat) && !Float.isNaN(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) Sun.place(lat, lon);
    }

    /** Older than {@code ms}, or from a time still to come: a TV's clock can be years off until it's set from the network. */
    static boolean older(long now, long at, long ms) {
        return now < at || now - at > ms;
    }

    /** True when either the IP location or the hourly forecast needs a network check now. */
    static boolean due(Context c) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        boolean upgrading = p.getInt("geo_way", 0) < GEO_WAY;
        if (!p.getBoolean("geo_manual", false)
                && (older(now, p.getLong("geo_at", 0), PLACE_MS) || upgrading)
                && android.os.SystemClock.elapsedRealtime() >= geoRetryAfterMs) {
            return true;
        }
        float lat = p.getFloat("geo_lat", Float.NaN), lon = p.getFloat("geo_lon", Float.NaN);
        return !Float.isNaN(lat) && !Float.isNaN(lon)
                && (older(now, p.getLong("wx_at", 0), WEATHER_MS) || !p.contains("wx_json")
                || p.getBoolean("wx_f", false) != fahrenheit(c));
    }

    /**
     * Off the main thread. Refreshes the place (daily, unless chosen by hand) and the weather
     * (hourly). Returns true when anything new was saved.
     */
    static boolean refresh(Context c) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        boolean changed = false;
        try {
            boolean upgrading = p.getInt("geo_way", 0) < GEO_WAY;
            if (!p.getBoolean("geo_manual", false)
                    && (older(now, p.getLong("geo_at", 0), PLACE_MS) || upgrading)
                    && android.os.SystemClock.elapsedRealtime() >= geoRetryAfterMs) {
                float pLat = p.getFloat("geo_lat", Float.NaN), pLon = p.getFloat("geo_lon", Float.NaN);
                Place was = Float.isNaN(pLat) || Float.isNaN(pLon) ? null : new Place(pLat, pLon, p.getString("wx_city", ""), "");
                Place[] answers = lookUp();
                int answered = 0;
                for (Place a : answers) if (a != null) answered++;
                Place g = agree(answers, was);
                if (g != null) {
                    geoBackoffMs = 5 * 60_000L;
                    geoRetryAfterMs = 0L;
                    boolean moved = was == null || km(g, was) > SAME_TOWN_KM
                            || (!g.city.isEmpty() && !g.city.equals(was.city));
                    SharedPreferences.Editor ed = p.edit().putFloat("geo_lat", (float) g.lat).putFloat("geo_lon", (float) g.lon)
                            .putString("wx_city", g.city).putString("geo_country", g.country)
                            .putLong("geo_at", now);
                    if (!upgrading || answered >= 2) ed.putInt("geo_way", GEO_WAY);
                    if (moved) ed.putLong("wx_at", 0L);
                    ed.apply();
                    placeSun(c);
                    changed = true;
                } else {
                    geoRetryAfterMs = android.os.SystemClock.elapsedRealtime() + geoBackoffMs;
                    geoBackoffMs = Math.min(geoBackoffMs * 2, 30 * 60_000L);
                }
            }
            float lat = p.getFloat("geo_lat", Float.NaN), lon = p.getFloat("geo_lon", Float.NaN);
            // the same one request carries the week and the next hours, for the weather card
            if (!Float.isNaN(lat) && !Float.isNaN(lon) && (older(now, p.getLong("wx_at", 0), WEATHER_MS) || !p.contains("wx_json")
                    || p.getBoolean("wx_f", false) != fahrenheit(c))) {
                String url = String.format(Locale.ROOT,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                                + "&current=temperature_2m,weather_code,is_day,apparent_temperature,relative_humidity_2m,wind_speed_10m"
                                + "&hourly=temperature_2m,weather_code,precipitation_probability,is_day&forecast_hours=36"
                                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=7"
                                + "&timezone=auto" + (fahrenheit(c) ? "&temperature_unit=fahrenheit&wind_speed_unit=mph" : ""),
                        lat, lon);
                String body = get(url);
                JSONObject cur = new JSONObject(body).getJSONObject("current");
                p.edit().putInt("wx_temp", (int) Math.round(cur.getDouble("temperature_2m"))).putInt("wx_code", cur.getInt("weather_code"))
                        .putBoolean("wx_day", cur.optInt("is_day", 1) == 1).putString("wx_json", body).putBoolean("wx_f", fahrenheit(c)).putLong("wx_at", now).apply();
                changed = true;
            }
        } catch (IOException | org.json.JSONException | RuntimeException ignored) {
            // offline or the service is down: keep the last reading
        }
        return changed;
    }

    /** Where one lookup puts the TV. */
    static final class Place {
        final double lat, lon;
        final String city, country;

        Place(double lat, double lon, String city, String country) {
            this.lat = lat;
            this.lon = lon;
            this.city = city;
            this.country = country;
        }
    }

    /**
     * How the saved place was found: a place saved an older way is looked up again once, so a TV
     * that was put in the wrong city gets the right one on the first refresh after the update.
     */
    private static final int GEO_WAY = 2;
    /** Two answers this close are the same town. */
    private static final double SAME_TOWN_KM = 30;

    /**
     * A single IP lookup can be a city off: a provider's IPv6 range is often filed under the
     * state's capital (Jio's under Jaipur for a TV in Jodhpur). So three look, at the same time,
     * and the place two of them agree on wins.
     */
    private static Place[] lookUp() {
        String[] urls = {"https://get.geojs.io/v1/ip/geo.json", "https://ipwho.is/", "https://ipinfo.io/json"};
        Place[] out = new Place[urls.length];
        Thread[] ts = new Thread[urls.length];
        for (int i = 0; i < urls.length; i++) {
            final int k = i;
            ts[i] = new Thread(() -> {
                try {
                    out[k] = parsePlace(new JSONObject(get(urls[k])));
                } catch (IOException | org.json.JSONException | RuntimeException ignored) {
                    // that one is down: the others still count
                }
            }, "geo-" + i);
            ts[i].start();
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 12_000L;
        for (Thread t : ts) {
            long left = deadline - android.os.SystemClock.elapsedRealtime();
            if (left <= 0) break;
            try {
                t.join(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return out.clone(); // a lookup still running past its wait can't change what is counted
    }

    private static String optClean(JSONObject g, String key) {
        if (g == null || g.isNull(key)) return "";
        String v = g.optString(key, "").trim();
        return "null".equalsIgnoreCase(v) ? "" : v;
    }

    /** GeoJS and ipwho.is give latitude and longitude, ipinfo.io a "lat,lon"; null for an answer with no place. */
    static Place parsePlace(JSONObject g) {
        double lat = g.optDouble("latitude"), lon = g.optDouble("longitude");
        String loc = optClean(g, "loc");
        int comma = loc.indexOf(',');
        if ((Double.isNaN(lat) || Double.isNaN(lon)) && comma > 0) {
            try {
                lat = Double.parseDouble(loc.substring(0, comma).trim());
                lon = Double.parseDouble(loc.substring(comma + 1).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return null;
        String city = optClean(g, "city");
        String country = optClean(g, "country_code");
        if (country.isEmpty()) country = optClean(g, "country");
        return new Place(lat, lon, city, country);
    }

    /**
     * The place two lookups agree on; with no two agreeing, the one that still matches where the TV
     * was, else the first that answered. Null when none did.
     */
    static Place agree(Place[] answers, Place was) {
        Place best = null, first = null, stay = null;
        int bestVotes = 0;
        for (Place a : answers) {
            if (a == null) continue;
            if (first == null) first = a;
            if (stay == null && was != null && km(a, was) <= SAME_TOWN_KM) stay = a;
            int votes = 0;
            for (Place b : answers) if (b != null && b != a && km(a, b) <= SAME_TOWN_KM) votes++;
            if (votes > bestVotes || (votes > 0 && votes == bestVotes && best != null && best.city.isEmpty() && !a.city.isEmpty())) {
                bestVotes = votes;
                best = a;
            }
        }
        return best != null ? best : stay != null ? stay : first;
    }

    /** Great-circle distance in km. */
    static double km(Place a, Place b) {
        double la1 = Math.toRadians(a.lat), la2 = Math.toRadians(b.lat), dLa = la2 - la1, dLo = Math.toRadians(b.lon - a.lon);
        double h = Math.sin(dLa / 2) * Math.sin(dLa / 2) + Math.cos(la1) * Math.cos(la2) * Math.sin(dLo / 2) * Math.sin(dLo / 2);
        return 2 * 6371 * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    private static String get(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestProperty("User-Agent", UA);
        con.setConnectTimeout(10_000);
        con.setReadTimeout(15_000);
        try {
            if (con.getResponseCode() != 200) throw new IOException("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            con.disconnect();
        }
    }
}

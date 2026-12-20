package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The News widget's stories: the latest from this TV's state or country ({@link NewsFeeds}), read
 * only while the widget is on Home. Kept on the TV with their pictures, so it opens with the last ones.
 */
final class News {
    /** Per profile: "" follows where the TV is, {@link #WHOLE} is all of the country, else a region's name. */
    static final String REGION = "news_region", WHOLE = "*";
    /** Per profile: two letters, or "" for the country the TV is in. */
    static final String COUNTRY = "news_country";
    /** Per profile, in India: "en", "hi", or "" for Aura's own language. */
    static final String LANGUAGE = "news_lang";

    /** Stories turn by themselves. */
    static final String AUTO = "news_auto";

    static final int KEEP = 8;
    private static final long FRESH_MS = 20 * 60_000L, METERED_MS = 90 * 60_000L, RETRY_MS = 3 * 60_000L, OLD_MS = 3 * 86_400_000L;
    private static final int PICTURE_W = 1280;
    private static volatile long retryAt;
    private static volatile String retryFor = "";

    private News() { }

    static final class Story {
        final String title, summary, source, url;
        final long time;
        /** The picture's path on this TV, or "" without one. */
        String picture;
        /** Where its picture is, until it's here. */
        String remote = "";

        Story(String title, String summary, String source, String url, long time, String picture) {
            this.title = title;
            this.summary = summary;
            // ":: India News Calling ::" without its dressing
            this.source = source.replaceAll("^[\\s:|*~•·-]+|[\\s:|*~•·-]+$", "");
            this.url = url;
            this.time = time;
            this.picture = picture;
        }

        /** "12 min ago"; "" when the feed gave no time. */
        String age() {
            return time <= 0 ? "" : Habits.ago(Math.max(0, System.currentTimeMillis() - time));
        }

        /** "Times of India · 12 min ago". */
        String byline() {
            String age = age();
            return source.isEmpty() ? age : age.isEmpty() ? source : source + "  ·  " + age;
        }
    }

    // ---- where --------------------------------------------------------------------------------

    static boolean hindi(Context c) {
        String l = Prefs.of(c).getString(LANGUAGE, "");
        return l.isEmpty() ? Locale.getDefault().getLanguage().equals("hi") : l.equals("hi");
    }

    static String country(Context c) {
        String cc = Prefs.of(c).getString(COUNTRY, "");
        return cc.length() == 2 ? cc : Weather.country(c);
    }

    /** The state or region read now, or "" for the whole country. */
    static String region(Context c) {
        String r = Prefs.of(c).getString(REGION, "");
        if (r.equals(WHOLE)) return "";
        if (!r.isEmpty()) return r;
        return follows(c) ? found(c) : "";
    }

    /** It goes by where this TV is. */
    static boolean follows(Context c) {
        SharedPreferences p = Prefs.of(c);
        return p.getString(REGION, "").isEmpty() && p.getString(COUNTRY, "").isEmpty();
    }

    /** The state the weather's place is in, once it's been looked up; "" before. */
    static String found(Context c) {
        SharedPreferences p = Prefs.device(c);
        return p.getString("news_place", "").equals(place(p)) ? p.getString("news_state", "") : "";
    }

    private static String place(SharedPreferences p) {
        return p.getString("wx_city", "") + "|" + p.getString("geo_country", "");
    }

    /** The place's name as it's shown: "Rajasthan", "राजस्थान", or the country's. */
    static String name(Context c) {
        return name(c, false);
    }

    /** {@code whole}: all of the country, whatever region the widget has (the lock screen can ask for it). */
    static String name(Context c, boolean whole) {
        String region = whole ? "" : region(c), country = country(c);
        if (region.isEmpty()) return countryName(country);
        NewsFeeds.Region r = NewsFeeds.region(country, region);
        return r == null ? region : shown(r);
    }

    static String shown(NewsFeeds.Region r) {
        return !r.hindi.isEmpty() && Locale.getDefault().getLanguage().equals("hi") ? r.hindi : r.name;
    }

    static String countryName(String cc) {
        if (cc.length() != 2) return Words.get(R.string.widget_news);
        String n = new Locale("", cc).getDisplayCountry();
        return n.isEmpty() ? cc : n;
    }

    // ---- kept ---------------------------------------------------------------------------------

    /** Names one place in one language: what's kept for it, and whether a tile still shows it. */
    static String key(Context c, boolean whole) {
        return Integer.toHexString((country(c) + "|" + (whole ? "" : region(c)) + "|" + (hindi(c) ? "hi" : Locale.getDefault().getLanguage())).hashCode());
    }

    private static File dir(Context c) {
        return new File(c.getFilesDir(), "news");
    }

    private static File index(Context c, boolean whole) {
        return new File(dir(c), key(c, whole) + ".json");
    }

    /** When the stories on show were read; 0 without any. */
    static long stamp(Context c, boolean whole) {
        return index(c, whole).lastModified();
    }

    static boolean stale(Context c, boolean whole) {
        long now = System.currentTimeMillis(), at = stamp(c, whole);
        if (retryFor.equals(key(c, whole)) && now < retryAt && now > retryAt - RETRY_MS) return false;
        return at == 0 || now < at || now - at > (DailyJob.metered(c) ? METERED_MS : FRESH_MS);
    }

    /** Off the main thread: the stories kept for this place. */
    static List<Story> load(Context c, boolean whole) {
        List<Story> out = new ArrayList<>();
        File f = index(c, whole);
        if (Profiles.kids(c) || !f.isFile()) return out;
        try (InputStream in = new FileInputStream(f)) {
            byte[] all = new byte[(int) f.length()];
            int n = 0;
            for (int r; n < all.length && (r = in.read(all, n, all.length - n)) > 0; ) n += r;
            JSONArray a = new JSONArray(new String(all, 0, n, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String pic = o.optString("pic");
                out.add(new Story(o.getString("title"), o.optString("sum"), o.optString("by"), o.optString("url"),
                        o.optLong("at"), !pic.isEmpty() && new File(pic).isFile() ? pic : ""));
            }
        } catch (IOException | JSONException ignored) {
        }
        return out;
    }

    /** Off the main thread: reads the latest stories and their pictures. True when there is something new to show. */
    static synchronized boolean refresh(Context c, boolean whole) {
        if (Profiles.kids(c) || !stale(c, whole)) return false;
        if (follows(c) && !whole) findState(c);
        final String key = key(c, whole), country = country(c), region = whole ? "" : region(c);
        File dir = dir(c);
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        String city = follows(c) && !whole ? Prefs.device(c).getString("wx_city", "") : "";
        List<Story> got = new ArrayList<>();
        for (String url : NewsFeeds.sources(country, region, city, hindi(c))) {
            try {
                // a quiet region's one or two stories come first, then what the next has for it
                for (Story s : pick(parse(Fresh.get(url), NewsFeeds.by(url)), System.currentTimeMillis())) if (got.size() < KEEP) got.add(s);
            } catch (IOException | XmlPullParserException | RuntimeException e) {
                continue; // that one is down, or no longer a feed: the next
            }
            if (got.size() < 3) continue;
            for (Story s : got) s.picture = picture(dir, s.remote);
            return write(dir, key, got);
        }
        retryFor = key;
        retryAt = System.currentTimeMillis() + RETRY_MS;
        return false;
    }

    private static boolean write(File dir, String key, List<Story> stories) {
        JSONArray a = new JSONArray();
        Set<String> used = new HashSet<>();
        try {
            for (Story s : stories) {
                a.put(new JSONObject().put("title", s.title).put("sum", s.summary).put("by", s.source)
                        .put("url", s.url).put("at", s.time).put("pic", s.picture));
                if (!s.picture.isEmpty()) used.add(new File(s.picture).getName());
            }
            File to = new File(dir, key + ".json"), tmp = new File(dir, key + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(to)) return false;
        } catch (IOException | JSONException e) {
            return false;
        }
        // another place's, or a story gone by: let go after two days, as another profile may still read there
        long old = System.currentTimeMillis() - 2 * 86_400_000L;
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) {
            //noinspection ResultOfMethodCallIgnored
            if (f.lastModified() < old && !used.contains(f.getName())) f.delete();
        }
        return true;
    }

    /** The state the weather's city is in, from the same geocoder Settings finds a city with. Kept until the city changes. */
    private static void findState(Context c) {
        SharedPreferences p = Prefs.device(c);
        String city = p.getString("wx_city", ""), at = place(p);
        if (city.isEmpty() || p.getString("news_place", "").equals(at)) return;
        try {
            JSONObject o = new JSONObject(new String(Fresh.get("https://geocoding-api.open-meteo.com/v1/search?count=10&language=en&name="
                    + java.net.URLEncoder.encode(city, "UTF-8")), StandardCharsets.UTF_8));
            String state = state(o.optJSONArray("results"), Weather.country(c), p.getFloat("geo_lat", Float.NaN), p.getFloat("geo_lon", Float.NaN));
            p.edit().putString("news_place", at).putString("news_state", state).apply();
        } catch (IOException | JSONException | RuntimeException ignored) {
            // offline: the whole country until it's known
        }
    }

    /** Of the towns by that name, the one in this country nearest the TV says the state. */
    static String state(JSONArray towns, String country, float lat, float lon) {
        String best = "";
        double least = Double.MAX_VALUE;
        for (int i = 0; towns != null && i < towns.length(); i++) {
            JSONObject t = towns.optJSONObject(i);
            if (t == null || !t.optString("country_code").equalsIgnoreCase(country) || t.optString("admin1").isEmpty()) continue;
            double km = Float.isNaN(lat) || Float.isNaN(lon) ? i : Weather.km(new Weather.Place(lat, lon, "", ""),
                    new Weather.Place(t.optDouble("latitude"), t.optDouble("longitude"), "", ""));
            if (km < least) {
                least = km;
                best = t.optString("admin1");
            }
        }
        return best;
    }

    // ---- reading a feed -----------------------------------------------------------------------

    /** The newest, each told once; those with a picture, unless there are hardly any. */
    static List<Story> pick(List<Story> all, long now) {
        List<Story> fresh = new ArrayList<>();
        Set<String> told = new HashSet<>();
        for (Story s : all) {
            if (fresh.size() >= 40) break;
            if (!told.add(NewsFeeds.plain(s.title)) || s.time > 0 && now - s.time > OLD_MS) continue;
            fresh.add(s);
        }
        java.util.Collections.sort(fresh, (a, b) -> Long.compare(b.time, a.time));
        List<Story> out = new ArrayList<>();
        for (Story s : fresh) if (out.size() < KEEP && !s.remote.isEmpty()) out.add(s);
        if (out.size() < 3) for (Story s : fresh) if (out.size() < KEEP && s.remote.isEmpty()) out.add(s);
        return out;
    }

    static List<Story> parse(byte[] xml, String by) throws XmlPullParserException, IOException {
        XmlPullParser x = android.util.Xml.newPullParser();
        try {
            // publishers leave a stray & or an HTML entity in a headline now and then
            x.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true);
        } catch (XmlPullParserException ignored) {
        }
        x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        // Android's parser takes no blank line before <?xml
        int lead = 0;
        while (lead < xml.length && (xml[lead] == ' ' || xml[lead] == '\n' || xml[lead] == '\r' || xml[lead] == '\t')) lead++;
        x.setInput(new ByteArrayInputStream(xml, lead, xml.length - lead), null);
        List<Story> out = new ArrayList<>();
        boolean in = false;
        String title = "", text = "", body = "", link = "", from = "", when = "", pic = "";
        int picW = 0;
        for (int e = x.getEventType(); e != XmlPullParser.END_DOCUMENT && out.size() < 60; ) {
            if (e == XmlPullParser.START_TAG) {
                String tag = x.getName();
                if (tag.equals("item") || tag.equals("entry")) {
                    in = true;
                    title = text = body = link = from = when = pic = "";
                    picW = 0;
                } else if (in) {
                    switch (tag) {
                        case "title":
                            if (title.isEmpty()) title = words(x);
                            break;
                        case "description":
                        case "summary":
                            if (text.isEmpty()) text = words(x);
                            break;
                        case "content:encoded":
                        case "content":
                            body = words(x);
                            break;
                        case "pubDate":
                        case "published":
                        case "dc:date":
                        case "updated":
                            if (when.isEmpty()) when = words(x);
                            break;
                        case "source":
                            from = words(x);
                            break;
                        case "link": {
                            String href = x.getAttributeValue(null, "href"), inside = words(x);
                            if (link.isEmpty()) link = href != null && !href.isEmpty() ? href : inside;
                            break;
                        }
                        case "image":
                        case "thumbimage":
                        case "fullimage":
                        case "imagem-destaque": {
                            String u = words(x);
                            if (pic.isEmpty() && u.startsWith("http")) pic = u;
                            break;
                        }
                        case "media:content":
                        case "media:thumbnail":
                        case "enclosure": {
                            String u = x.getAttributeValue(null, "url"), type = x.getAttributeValue(null, "type"), medium = x.getAttributeValue(null, "medium");
                            int w = number(x.getAttributeValue(null, "width"));
                            boolean image = type != null && !type.isEmpty() ? type.startsWith("image") : medium == null || medium.equals("image");
                            // the widest, up to a little past what a TV shows
                            if (u != null && image && !u.matches("(?i).*\\.(mp4|m3u8|mp3|webm)(\\?.*)?")
                                    && (pic.isEmpty() || w > picW && w <= 2000)) {
                                pic = u;
                                picW = w;
                            }
                            break;
                        }
                        default:
                            break;
                    }
                }
            } else if (e == XmlPullParser.END_TAG && in && (x.getName().equals("item") || x.getName().equals("entry"))) {
                in = false;
                if (pic.isEmpty()) pic = firstPicture(text);
                if (pic.isEmpty()) pic = firstPicture(body);
                String t = plain(title), source = by.isEmpty() ? plain(from) : by;
                // Google News ends every headline with who wrote it, and its summary is only more headlines
                if (by.isEmpty() && !source.isEmpty() && t.endsWith(" - " + source)) t = t.substring(0, t.length() - source.length() - 3).trim();
                String sum = by.isEmpty() ? "" : plain(text);
                if (sum.length() < 40 && !body.isEmpty() && !by.isEmpty()) sum = plain(body);
                if (sum.startsWith(t)) sum = sum.substring(t.length()).trim();
                if (sum.length() > 420) {
                    int cut = sum.lastIndexOf(' ', 420);
                    sum = sum.substring(0, cut > 0 ? cut : 420) + "…";
                }
                if (!t.isEmpty()) {
                    Story s = new Story(t, sum, source, link(link.trim()), time(when), "");
                    s.remote = bigger(pic);
                    out.add(s);
                }
            }
            try {
                e = x.next();
            } catch (XmlPullParserException broken) {
                // a slip further down the feed: the stories before it are good
                if (out.isEmpty()) throw broken;
                break;
            }
        }
        // the same picture on story after story is the publisher's logo, standing in for none
        java.util.Map<String, Integer> told = new java.util.HashMap<>();
        for (Story s : out) told.put(s.remote, (told.containsKey(s.remote) ? told.get(s.remote) : 0) + 1);
        for (Story s : out) if (told.get(s.remote) >= 3) s.remote = "";
        return out;
    }

    /** What's written in this element, whatever markup it has inside. */
    private static String words(XmlPullParser x) throws XmlPullParserException, IOException {
        StringBuilder b = new StringBuilder();
        for (int depth = 1; depth > 0; ) {
            int e = x.next();
            if (e == XmlPullParser.TEXT) b.append(x.getText());
            else if (e == XmlPullParser.START_TAG) depth++;
            else if (e == XmlPullParser.END_TAG) depth--;
            else if (e == XmlPullParser.END_DOCUMENT) break;
        }
        return b.toString().trim();
    }

    @SuppressWarnings("deprecation") // the two-argument one is Android 7 and up
    private static String plain(String html) {
        if (html.isEmpty()) return "";
        String s = html.indexOf('<') >= 0 || html.indexOf('&') >= 0
                ? android.text.Html.fromHtml(html.replaceAll("(?is)<(script|style|figcaption)[^>]*>.*?</\\1>", " ")).toString() : html;
        return s.replace('\uFFFC', ' ').replaceAll("[\\s\\u00A0]+", " ").trim();
    }

    private static final Pattern IMG = Pattern.compile("<img[^>]+?src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

    private static String firstPicture(String html) {
        Matcher m = IMG.matcher(html);
        while (m.find()) {
            String u = m.group(1).replace("&amp;", "&");
            // counters and share buttons are pictures too
            if (u.startsWith("http") && !u.matches("(?i).*(feedburner|doubleclick|pixel|logo|\\.gif).*")) return u;
        }
        return "";
    }

    private static final Pattern TOI_PHOTO = Pattern.compile("(?:photo/|msid-)(\\d+)"),
            TOI_STORY = Pattern.compile("timesofindia\\.indiatimes\\.com/.*/articleshow/(\\d+)\\.cms");

    /** The same picture at a size for a TV, where the publisher's address says how big; always over https. */
    static String bigger(String u) {
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        if (u.contains("indiatimes.com") || u.contains("toiimg.com")) {
            Matcher m = TOI_PHOTO.matcher(u);
            // mode 6 crops to the shape; 4 squashes a tall photograph into it
            // 47529300 is its red "TOI" card, sent where a story has no photograph
            if (m.find()) return m.group(1).equals("47529300") ? "" : "https://static.toiimg.com/thumb/msid-" + m.group(1) + ",width-1280,height-720,resizemode-6/photo.jpg";
        }
        if (u.contains("ichef.bbci.co.uk/ace/standard/240/")) {
            return u.replace("/standard/240/", "/standard/976/") + (u.endsWith(".webp") ? "" : ".webp");
        }
        return u;
    }

    /** A story's address without what only counts readers, short enough for a code a phone can scan. */
    static String link(String u) {
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        Matcher m = TOI_STORY.matcher(u);
        if (m.find()) return "https://timesofindia.indiatimes.com/articleshow/" + m.group(1) + ".cms";
        int q = u.indexOf('?');
        if (q > 0 && u.substring(q).matches("(?i)\\?(at_|utm_|ftag|cmp|xtor|source=rss|partner).*")) u = u.substring(0, q);
        int hash = u.indexOf('#');
        return hash > 0 ? u.substring(0, hash) : u;
    }

    private static int number(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static final Pattern RFC = Pattern.compile("(\\d{1,2})\\s+(\\p{L}{3})\\p{L}*\\.?\\s+(\\d{4})\\s+(\\d{1,2}):(\\d\\d)(?::(\\d\\d))?\\s*(\\S*)"),
            ISO = Pattern.compile("(\\d{4})-(\\d\\d)-(\\d\\d)[T ](\\d\\d):(\\d\\d)(?::(\\d\\d))?(?:\\.\\d+)?\\s*(\\S*)"),
            OFFSET = Pattern.compile("([+-])(\\d\\d):?(\\d\\d)");
    private static final String[] MONTHS = {"jan gen ene", "feb fev fév", "mar mär mrz", "apr abr avr", "may mag mai", "jun giu", "jul lug",
            "aug ago aoû", "sep set", "oct ott okt out", "nov", "dec dic dez déc"};

    /** When, however the feed writes it (the day's name in its own language, or a plain timestamp); 0 if it can't be read. */
    static long time(String s) {
        Matcher m = RFC.matcher(s);
        int year, month = -1, day;
        if (m.find()) {
            String name = m.group(2).toLowerCase(Locale.ROOT);
            for (int i = 0; i < 12; i++) if ((" " + MONTHS[i] + " ").contains(" " + name + " ")) month = i;
            day = Integer.parseInt(m.group(1));
            year = Integer.parseInt(m.group(3));
        } else {
            m = ISO.matcher(s);
            if (!m.find()) return 0;
            year = Integer.parseInt(m.group(1));
            month = Integer.parseInt(m.group(2)) - 1;
            day = Integer.parseInt(m.group(3));
        }
        if (month < 0 || month > 11) return 0;
        java.util.Calendar c = new java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("GMT"), Locale.ROOT);
        c.clear();
        c.set(year, month, day, Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), number(m.group(6)));
        // a feed whose clock runs ahead: now
        return Math.min(c.getTimeInMillis() - zone(m.group(7)), System.currentTimeMillis());
    }

    private static long zone(String z) {
        Matcher m = OFFSET.matcher(z);
        if (m.find()) return (m.group(1).equals("-") ? -1 : 1) * (Integer.parseInt(m.group(2)) * 60L + Integer.parseInt(m.group(3))) * 60_000L;
        final long h = 3_600_000L;
        switch (z.toUpperCase(Locale.ROOT)) {
            case "EDT": return -4 * h;
            case "EST":
            case "CDT": return -5 * h;
            case "CST":
            case "MDT": return -6 * h;
            case "MST":
            case "PDT": return -7 * h;
            case "PST": return -8 * h;
            case "CET": return h;
            case "CEST": return 2 * h;
            case "IST": return 5 * h + h / 2;
            default: return 0;
        }
    }

    /** The story's picture, kept at the size the large tile and the page draw it; its path, or "" without one. */
    private static String picture(File dir, String url) {
        if (url.isEmpty()) return "";
        File f = new File(dir, Integer.toHexString(url.hashCode()) + ".jpg"), tmp = new File(dir, f.getName() + ".part");
        if (f.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            f.setLastModified(System.currentTimeMillis());
            return f.getPath();
        }
        Bitmap b = null;
        try {
            byte[] raw = Fresh.get(url);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            // a counter, or a thumbnail that would be all grain
            if (o.outWidth < 200 || o.outHeight < 110) return "";
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (o.outWidth / (o.inSampleSize * 2) >= PICTURE_W || o.outHeight / o.inSampleSize > 2 * PICTURE_W) o.inSampleSize *= 2;
            b = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (b == null) return "";
            if (b.getWidth() > PICTURE_W * 1.2f) {
                Bitmap s = Bitmap.createScaledBitmap(b, PICTURE_W, Math.max(1, Math.round(b.getHeight() * PICTURE_W / (float) b.getWidth())), true);
                if (s != b) b.recycle();
                b = s;
            }
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (!b.compress(Bitmap.CompressFormat.JPEG, 88, out)) return "";
            }
            return tmp.renameTo(f) ? f.getPath() : "";
        } catch (IOException | OutOfMemoryError | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return "";
        } finally {
            if (b != null) b.recycle();
        }
    }
}

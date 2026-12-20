package app.aura.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Where the News widget reads: publishers' own public RSS feeds, by country and by state or region,
 * chosen because they carry a photograph with each story. A place without one here is asked of Google
 * News, which has words only. Nothing but the feed is asked for: no account, no identifier.
 */
final class NewsFeeds {
    private NewsFeeds() { }

    /** One state or region: its name here, the other names it goes by, and its feed ("" for none of its own). */
    static final class Region {
        final String name, hindi, feed, feedHi;
        private final String[] also;

        Region(String name, String hindi, String feed, String feedHi, String... also) {
            this.name = name;
            this.hindi = hindi;
            this.feed = feed;
            this.feedHi = feedHi;
            this.also = also;
        }

        boolean is(String other) {
            String o = plain(other);
            if (o.isEmpty()) return false;
            if (plain(name).equals(o)) return true;
            for (String a : also) if (plain(a).equals(o)) return true;
            return false;
        }
    }

    /** The whole country's feed, and the language Google News is asked in there. */
    private static final String[][] COUNTRIES = {
            {"IN", "en", "toi:-2128936835"},
            {"GB", "en", "bbc:uk"},
            {"US", "en", "https://www.cbsnews.com/latest/rss/us"},
            {"DE", "de", "https://www.tagesschau.de/index~rss2.xml"},
            {"FR", "fr", "https://www.francetvinfo.fr/titres.rss"},
            {"ES", "es", "https://feeds.elpais.com/mrss-s/pages/ep/site/elpais.com/portada"},
            {"IT", "it", "https://tg24.sky.it/rss/tg24.xml"},
            {"CA", "en", "cbc:topstories"},
            {"AU", "en", "https://www.abc.net.au/news/feed/51120/rss.xml"},
            {"IE", "en", "https://www.rte.ie/feeds/rss/?index=/news/"},
            {"BR", "pt", "bbc:portuguese"},
            {"PT", "pt", "https://www.rtp.pt/noticias/rss"},
            {"TR", "tr", "https://www.trthaber.com/sondakika_articles.rss"},
            {"TH", "th", "bbc:thai"},
            {"NL", "nl", "https://feeds.nos.nl/nosnieuwsalgemeen"},
            {"CH", "de", "https://www.srf.ch/news/bnf/rss/1646"},
            {"MX", "es", "https://feeds.elpais.com/mrss-s/pages/ep/site/elpais.com/section/mexico/portada"},
            {"PK", "en", "https://www.dawn.com/feeds/home"},
            {"BD", "bn", "https://www.prothomalo.com/feed/"},
            {"ID", "id", "https://www.antaranews.com/rss/terkini.xml"},
            {"MY", "en", "https://www.malaymail.com/feed/rss/malaysia"},
            {"SG", "en", "https://www.channelnewsasia.com/api/v1/rss-outbound-feed?_format=xml"},
            {"PH", "en", "https://data.gmanetwork.com/gno/rss/news/feed.xml"},
            {"AE", "en", "https://gulfnews.com/stories.rss"},
            {"ZA", "en", "https://www.dailymaverick.co.za/dmrss/"},
            {"NG", "en", "https://punchng.com/feed/"},
            {"JP", "en", "https://www.japantimes.co.jp/feed/"},
            {"KR", "en", "https://en.yna.co.kr/RSS/news.xml"},
    };

    private static final Region[] INDIA = {
            new Region("Andhra Pradesh", "आंध्र प्रदेश", "hindu:andhra-pradesh", ""),
            new Region("Assam", "असम", "toi:4118215", ""),
            new Region("Bihar", "बिहार", "toi:-2128817995", "n18:bihar"),
            new Region("Chandigarh", "चंडीगढ़", "toi:-2128816762", "n18:punjab"),
            new Region("Chhattisgarh", "छत्तीसगढ़", "toi:3942663", "n18:chhattisgarh"),
            new Region("Delhi", "दिल्ली", "toi:-2128839596", "n18:delhi", "National Capital Territory of Delhi", "NCT"),
            new Region("Goa", "गोवा", "toi:3012535", ""),
            new Region("Gujarat", "गुजरात", "toi:-2128821153", "n18:gujarat"),
            new Region("Haryana", "हरियाणा", "toi:-2128816762", "n18:haryana"),
            new Region("Himachal Pradesh", "हिमाचल प्रदेश", "", "n18:himachal-pradesh"),
            new Region("Jammu and Kashmir", "जम्मू-कश्मीर", "", "n18:jammu-and-kashmir", "Jammu & Kashmir", "Ladakh"),
            new Region("Jharkhand", "झारखंड", "toi:4118245", "n18:jharkhand"),
            new Region("Karnataka", "कर्नाटक", "toi:-2128833038", ""),
            new Region("Kerala", "केरल", "hindu:kerala", ""),
            new Region("Madhya Pradesh", "मध्य प्रदेश", "", "n18:madhya-pradesh"),
            new Region("Maharashtra", "महाराष्ट्र", "toi:-2128838597", "n18:maharashtra"),
            new Region("Manipur", "मणिपुर", "", ""),
            new Region("Meghalaya", "मेघालय", "", ""),
            new Region("Mizoram", "मिज़ोरम", "", ""),
            new Region("Nagaland", "नागालैंड", "", ""),
            new Region("Odisha", "ओडिशा", "toi:4118235", "", "Orissa"),
            new Region("Puducherry", "पुदुचेरी", "", "", "Pondicherry"),
            new Region("Punjab", "पंजाब", "toi:-2128816762", "n18:punjab"),
            new Region("Rajasthan", "राजस्थान", "toi:3012544", "n18:rajasthan"),
            new Region("Sikkim", "सिक्किम", "", ""),
            new Region("Tamil Nadu", "तमिलनाडु", "toi:2950623", ""),
            new Region("Telangana", "तेलंगाना", "toi:-2128816011", ""),
            new Region("Tripura", "त्रिपुरा", "", ""),
            new Region("Uttar Pradesh", "उत्तर प्रदेश", "toi:-2128819658", "n18:uttar-pradesh"),
            new Region("Uttarakhand", "उत्तराखंड", "toi:8021716", "n18:uttarakhand", "Uttaranchal"),
            new Region("West Bengal", "पश्चिम बंगाल", "toi:-2128830821", ""),
    };

    /** Elsewhere: country, the region as it's called there, its feed, then its other names. */
    private static final String[][] REGIONS = {
            {"GB", "England", "bbc:england"}, {"GB", "London", "bbc:england/london", "Greater London"},
            {"GB", "Northern Ireland", "bbc:northern_ireland"}, {"GB", "Scotland", "bbc:scotland"}, {"GB", "Wales", "bbc:wales"},

            {"DE", "Baden-Württemberg", "ard:badenwuerttemberg"}, {"DE", "Bayern", "ard:bayern", "Bavaria"},
            {"DE", "Berlin", "ard:berlin", "State of Berlin", "Land Berlin"}, {"DE", "Brandenburg", "ard:brandenburg"},
            {"DE", "Bremen", "ard:bremen"}, {"DE", "Hamburg", "ard:hamburg"}, {"DE", "Hessen", "ard:hessen", "Hesse"},
            {"DE", "Mecklenburg-Vorpommern", "ard:mecklenburgvorpommern", "Mecklenburg-Western Pomerania"},
            {"DE", "Niedersachsen", "ard:niedersachsen", "Lower Saxony"},
            {"DE", "Nordrhein-Westfalen", "ard:nordrheinwestfalen", "North Rhine-Westphalia"},
            {"DE", "Rheinland-Pfalz", "ard:rheinlandpfalz", "Rhineland-Palatinate"}, {"DE", "Saarland", "ard:saarland"},
            {"DE", "Sachsen", "ard:sachsen", "Saxony"}, {"DE", "Sachsen-Anhalt", "ard:sachsenanhalt", "Saxony-Anhalt"},
            {"DE", "Schleswig-Holstein", "ard:schleswigholstein"}, {"DE", "Thüringen", "ard:thueringen", "Thuringia"},

            {"FR", "Auvergne-Rhône-Alpes", "f3:auvergne-rhone-alpes"}, {"FR", "Bourgogne-Franche-Comté", "f3:bourgogne-franche-comte"},
            {"FR", "Bretagne", "f3:bretagne", "Brittany"}, {"FR", "Centre-Val de Loire", "f3:centre-val-de-loire", "Centre"},
            {"FR", "Corse", "f3:corse", "Corsica"}, {"FR", "Grand Est", "f3:grand-est"}, {"FR", "Hauts-de-France", "f3:hauts-de-france"},
            {"FR", "Île-de-France", "f3:paris-ile-de-france"}, {"FR", "Normandie", "f3:normandie", "Normandy"},
            {"FR", "Nouvelle-Aquitaine", "f3:nouvelle-aquitaine"}, {"FR", "Occitanie", "f3:occitanie", "Occitania"},
            {"FR", "Pays de la Loire", "f3:pays-de-la-loire"},
            {"FR", "Provence-Alpes-Côte d’Azur", "f3:provence-alpes-cote-d-azur", "Provence-Alpes-Côte d'Azur"},

            {"ES", "Andalucía", "ep:andalucia", "Andalusia"}, {"ES", "Aragón", "", "Aragon"}, {"ES", "Cataluña", "ep:catalunya", "Catalonia", "Catalunya"},
            {"ES", "Comunidad de Madrid", "ep:madrid", "Madrid", "Community of Madrid"},
            {"ES", "Comunitat Valenciana", "ep:comunidad-valenciana", "Valencia", "Valencian Community"},
            {"ES", "Galicia", "ep:galicia"}, {"ES", "País Vasco", "", "Basque Country", "Euskadi"},

            {"US", "California", "cbs:losangeles"}, {"US", "Colorado", "cbs:colorado"}, {"US", "Florida", "cbs:miami"},
            {"US", "Georgia", "cbs:atlanta"}, {"US", "Illinois", "cbs:chicago"}, {"US", "Maryland", "cbs:baltimore"},
            {"US", "Massachusetts", "cbs:boston"}, {"US", "Michigan", "cbs:detroit"}, {"US", "Minnesota", "cbs:minnesota"},
            {"US", "New Jersey", "cbs:newyork"}, {"US", "New York", "cbs:newyork", "New York State"},
            {"US", "Pennsylvania", "cbs:philadelphia"}, {"US", "Texas", "cbs:texas"},

            {"CA", "Alberta", "cbc:canada-calgary"}, {"CA", "British Columbia", "cbc:canada-britishcolumbia"},
            {"CA", "Manitoba", "cbc:canada-manitoba"}, {"CA", "New Brunswick", "cbc:canada-newbrunswick"},
            {"CA", "Newfoundland and Labrador", "cbc:canada-newfoundland", "Newfoundland"},
            {"CA", "Nova Scotia", "cbc:canada-novascotia"}, {"CA", "Ontario", "cbc:canada-toronto"},
            {"CA", "Prince Edward Island", "cbc:canada-pei"}, {"CA", "Québec", "cbc:canada-montreal", "Quebec"},
            {"CA", "Saskatchewan", "cbc:canada-saskatchewan"},

            {"AU", "New South Wales", ""}, {"AU", "Queensland", ""}, {"AU", "South Australia", ""}, {"AU", "Tasmania", ""},
            {"AU", "Victoria", ""}, {"AU", "Western Australia", ""},
            {"IT", "Campania", ""}, {"IT", "Emilia-Romagna", ""}, {"IT", "Lazio", "", "Latium"}, {"IT", "Lombardia", "", "Lombardy"},
            {"IT", "Piemonte", "", "Piedmont"}, {"IT", "Puglia", "", "Apulia"}, {"IT", "Sardegna", "", "Sardinia"},
            {"IT", "Sicilia", "", "Sicily"}, {"IT", "Toscana", "", "Tuscany"}, {"IT", "Veneto", ""},
            {"BR", "Bahia", ""}, {"BR", "Ceará", ""}, {"BR", "Minas Gerais", ""}, {"BR", "Paraná", ""}, {"BR", "Pernambuco", ""},
            {"BR", "Rio de Janeiro", ""}, {"BR", "Rio Grande do Sul", ""}, {"BR", "Santa Catarina", ""}, {"BR", "São Paulo", ""},
    };

    static List<String> countries() {
        List<String> out = new ArrayList<>();
        for (String[] c : COUNTRIES) out.add(c[0]);
        return out;
    }

    static List<Region> regions(String country) {
        List<Region> out = new ArrayList<>();
        if ("IN".equals(country)) {
            java.util.Collections.addAll(out, INDIA);
            return out;
        }
        for (String[] r : REGIONS) {
            if (!r[0].equals(country)) continue;
            out.add(new Region(r[1], "", r[2], "", java.util.Arrays.copyOfRange(r, 3, r.length)));
        }
        return out;
    }

    /** The region that goes by {@code name} in {@code country}; null when it isn't one of these. */
    static Region region(String country, String name) {
        for (Region r : regions(country)) if (r.is(name)) return r;
        return null;
    }

    /** Where to read, the best first: the region's own feed, Google News for it, then the country's. */
    static List<String> sources(String country, String region, String city, boolean hindi) {
        List<String> out = new ArrayList<>();
        String[] home = null;
        for (String[] c : COUNTRIES) if (c[0].equals(country)) home = c;
        boolean hi = hindi && "IN".equals(country);
        String lang = hi ? "hi" : home != null ? home[1] : Locale.getDefault().getLanguage();
        if (!region.isEmpty()) {
            Region r = region(country, region);
            if (r != null) {
                if (hi && !r.feedHi.isEmpty()) out.add(expand(r.feedHi));
                else if (!hi && !r.feed.isEmpty()) out.add(expand(r.feed));
            }
            // asked by its city, the stories are the place's own; by a state's name they take in its teams
            if (out.isEmpty() && !city.isEmpty()) out.add(google("headlines/section/geo/" + enc(city), lang, country, ""));
            // and for a quiet day in a region that has its own feed
            out.add(google("search", lang, country, "q=" + enc((hi && r != null ? r.hindi : region) + " when:2d") + "&"));
        }
        if (hi) out.add(expand("n18:nation"));
        else if (home != null) out.add(expand(home[2]));
        if (!country.isEmpty()) out.add(google("", lang, country, ""));
        else out.add(expand("bbc:world"));
        return out;
    }

    private static String google(String path, String lang, String country, String query) {
        boolean brazil = lang.equals("pt") && country.equals("BR");
        String hl = lang.equals("en") ? "en-" + country : brazil ? "pt-BR" : lang;
        return "https://news.google.com/rss" + (path.isEmpty() ? "" : "/" + path) + "?" + query
                + "hl=" + hl + "&gl=" + country + "&ceid=" + country + ":" + (brazil ? "pt-419" : lang);
    }

    static String expand(String feed) {
        int at = feed.indexOf(':');
        String kind = at < 0 ? "" : feed.substring(0, at), id = feed.substring(at + 1);
        switch (kind) {
            case "toi": return "https://timesofindia.indiatimes.com/rssfeeds/" + id + ".cms";
            case "hindu": return "https://www.thehindu.com/news/national/" + id + "/feeder/default.rss";
            case "n18": return "https://hindi.news18.com/rss/khabar/" + id + "/" + id + ".xml";
            case "bbc": return id.matches("uk|england.*|scotland|wales|northern_ireland|world")
                    ? "https://feeds.bbci.co.uk/news/" + id + "/rss.xml" : "https://feeds.bbci.co.uk/" + id + "/rss.xml";
            case "ard": return "https://www.tagesschau.de/inland/regional/" + id + "/index~rss2.xml";
            case "f3": return "https://france3-regions.francetvinfo.fr/" + id + "/rss";
            case "ep": return "https://feeds.elpais.com/mrss-s/list/ep/site/elpais.com/section/espana/subsection/" + id;
            case "cbs": return "https://www.cbsnews.com/" + id + "/latest/rss/main";
            case "cbc": return "https://www.cbc.ca/webfeed/rss/rss-" + id;
            default: return feed;
        }
    }

    private static final String[][] WHO = {{"indiatimes", "Times of India"}, {"thehindu", "The Hindu"}, {"news18", "News18"},
            {"bbci", "BBC News"}, {"tagesschau", "tagesschau"}, {"france3", "ici"}, {"francetvinfo", "franceinfo"},
            {"elpais", "El País"}, {"cbsnews", "CBS News"}, {"cbc.ca", "CBC"}, {"sky.it", "Sky TG24"}, {"abc.net.au", "ABC News"},
            {"rte.ie", "RTÉ"}, {"rtp.pt", "RTP"}, {"trthaber", "TRT Haber"}, {"nos.nl", "NOS"}, {"srf.ch", "SRF"}, {"dawn.com", "Dawn"},
            {"prothomalo", "Prothom Alo"}, {"antaranews", "ANTARA"}, {"malaymail", "Malay Mail"}, {"channelnewsasia", "CNA"},
            {"gmanetwork", "GMA News"}, {"gulfnews", "Gulf News"}, {"dailymaverick", "Daily Maverick"}, {"punchng", "Punch"},
            {"japantimes", "The Japan Times"}, {"yna.co.kr", "Yonhap"}};

    /** Who a feed is by, shown with every story; "" for Google News, whose stories each name their own. */
    static String by(String url) {
        for (String[] w : WHO) if (url.contains(w[0])) return w[1];
        return "";
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    /** A name without its accents, hyphens and case, for comparing. */
    static String plain(String s) {
        if (s == null) return "";
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("[\\u0300-\\u036f]+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{Nd}]+", " ").trim();
    }
}

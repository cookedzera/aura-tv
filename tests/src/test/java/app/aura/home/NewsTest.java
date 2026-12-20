package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** The News widget: where it reads for each place, and that publishers' different feeds all come out as stories. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class NewsTest {
    private static List<News.Story> read(String items, String by) throws Exception {
        return News.parse(("\n<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss xmlns:media=\"http://search.yahoo.com/mrss/\"><channel><title>Feed</title>"
                + items + "</channel></rss>").getBytes(StandardCharsets.UTF_8), by);
    }

    @Test
    public void theRegionsOwnFeedComesFirstThenTheCountrys() {
        List<String> s = NewsFeeds.sources("IN", "Rajasthan", "Jaipur", false);
        Assert.assertEquals("https://timesofindia.indiatimes.com/rssfeeds/3012544.cms", s.get(0));
        Assert.assertEquals("https://hindi.news18.com/rss/khabar/rajasthan/rajasthan.xml", NewsFeeds.sources("IN", "Rajasthan", "", true).get(0));
        Assert.assertTrue(NewsFeeds.sources("DE", "Bavaria", "", false).get(0).endsWith("/regional/bayern/index~rss2.xml"));
        Assert.assertEquals("https://feeds.bbci.co.uk/news/uk/rss.xml", NewsFeeds.sources("GB", "", "", false).get(0));
        // a quiet region is topped up with its own news before the country's
        Assert.assertTrue(s.get(1), s.get(1).contains("search?q=Rajasthan%20when%3A2d&"));
        Assert.assertTrue(s.get(2), s.get(2).startsWith("https://timesofindia"));
        // nowhere known: the world's
        Assert.assertEquals("https://feeds.bbci.co.uk/news/world/rss.xml", NewsFeeds.sources("", "", "", false).get(0));
    }

    @Test
    public void aPlaceWithNoFeedOfItsOwnIsAskedOfGoogleNews() {
        List<String> s = NewsFeeds.sources("IN", "Arunachal Pradesh", "Itanagar", false);
        Assert.assertTrue(s.get(0), s.get(0).startsWith("https://news.google.com/rss/headlines/section/geo/Itanagar?hl=en-IN&gl=IN"));
        Assert.assertTrue(s.get(1), s.get(1).contains("search?q=Arunachal%20Pradesh%20when%3A2d&"));
        // Hindi was asked for where only English is published: Google has both
        Assert.assertTrue(NewsFeeds.sources("IN", "Kerala", "", true).get(0).contains("hl=hi&gl=IN&ceid=IN:hi"));
        Assert.assertTrue(NewsFeeds.sources("BR", "São Paulo", "", false).get(0).contains("hl=pt-BR&gl=BR&ceid=BR:pt-419"));
    }

    @Test
    public void everyFeedNamedHasAPublisherAndEveryRegionIsFoundByItsName() {
        for (String cc : NewsFeeds.countries()) {
            String own = NewsFeeds.sources(cc, "", "", false).get(0);
            Assert.assertTrue(own, own.startsWith("https://") && !NewsFeeds.by(own).isEmpty());
            for (NewsFeeds.Region r : NewsFeeds.regions(cc)) {
                Assert.assertSame(r.name, r.name, NewsFeeds.region(cc, r.name).name);
                for (String f : new String[]{r.feed, r.feedHi}) {
                    if (!f.isEmpty()) Assert.assertFalse(r.name, NewsFeeds.by(NewsFeeds.expand(f)).isEmpty());
                }
            }
        }
        Assert.assertEquals("Delhi", NewsFeeds.region("IN", "National Capital Territory of Delhi").name);
        Assert.assertEquals("Île-de-France", NewsFeeds.region("FR", "Ile de France").name);
    }

    @Test
    public void publishersWayOfWritingAStoryAllReadTheSame() throws Exception {
        List<News.Story> all = read(
                // Times of India: a lead picture and a link in the description, a plain timestamp
                "<item><title><![CDATA[Jaipur & the lake]]></title><description>&lt;a href=\"x\"&gt;&lt;img src=\"https://timesofindia.indiatimes.com/photo/136815216.cms\" /&gt;&lt;/a&gt;<![CDATA[Water is back in the lake after ten dry years in the city.]]></description>"
                        + "<link>https://timesofindia.indiatimes.com/city/jaipur/a-long-name/articleshow/136815216.cms</link><pubDate>2026-01-02T15:12:03+05:30</pubDate></item>"
                        // the BBC: a small picture, a link that counts readers
                        + "<item><title>Two</title><description>Short words about the second one here.</description><link>https://www.bbc.co.uk/news/articles/abc?at_medium=RSS&amp;at_campaign=rss</link>"
                        + "<pubDate>Thu, 01 Jan 2026 08:34:06 GMT</pubDate><media:thumbnail width=\"240\" height=\"135\" url=\"https://ichef.bbci.co.uk/ace/standard/240/x/a.jpg\"/></item>"
                        // several sizes, and a film that isn't a picture
                        + "<item><title>Three</title><link>http://a.b/3</link><pubDate>gio, 01 gen 2026 09:00:00 GMT</pubDate><enclosure type=\"video/mp4\" url=\"https://a.b/v.mp4\"/>"
                        + "<media:content url=\"https://a.b/s.jpg\" width=\"144\"/><media:content url=\"https://a.b/l.jpg\" width=\"1024\"/><media:content url=\"https://a.b/huge.jpg\" width=\"5000\"/></item>", "X");
        Assert.assertEquals(3, all.size());
        News.Story one = all.get(0), two = all.get(1), three = all.get(2);
        Assert.assertEquals("Jaipur & the lake", one.title);
        Assert.assertEquals("Water is back in the lake after ten dry years in the city.", one.summary);
        Assert.assertEquals("https://timesofindia.indiatimes.com/articleshow/136815216.cms", one.url);
        Assert.assertTrue(one.remote, one.remote.contains("msid-136815216,width-1280"));
        Assert.assertEquals(1767346923000L, one.time);
        Assert.assertEquals("https://www.bbc.co.uk/news/articles/abc", two.url);
        Assert.assertEquals("https://ichef.bbci.co.uk/ace/standard/976/x/a.jpg.webp", two.remote);
        Assert.assertEquals("https://a.b/l.jpg", three.remote);
        Assert.assertEquals("https://a.b/3", three.url);
        Assert.assertEquals(1767258000000L, three.time);
    }

    @Test
    public void aPublishersLogoIsNoPhotograph() throws Exception {
        StringBuilder b = new StringBuilder("<item><title>No photo</title><enclosure type=\"image/jpeg\" url=\"https://static.toiimg.com/photo/msid-47529300.cms\"/></item>");
        for (int i = 0; i < 5; i++) b.append("<item><title>S").append(i).append("</title><enclosure type=\"image/jpeg\" url=\"https://a.b/").append(i < 3 ? "logo" : "p" + i).append(".jpg\"/></item>");
        List<News.Story> all = read(b.toString(), "X");
        for (int i = 0; i < 4; i++) Assert.assertEquals("", all.get(i).remote);
        Assert.assertEquals("https://a.b/p3.jpg", all.get(4).remote);
        Assert.assertEquals("https://a.b/p4.jpg", all.get(5).remote);
    }

    @Test
    public void aTallPhotographIsCroppedNotSquashed() {
        Assert.assertTrue(News.bigger("https://static.toiimg.com/photo/msid-136809149.cms").endsWith("width-1280,height-720,resizemode-6/photo.jpg"));
        Assert.assertEquals("India News Calling", new News.Story("T", "", ":: India News Calling ::", "", 0, "").source);
        Assert.assertEquals("News18", new News.Story("T", "", "News18", "", 0, "").source);
    }

    @Test
    public void thePageIsPaintedWithAPhotographAndWithout() {
        Assert.assertEquals(960, NewsSheet.compose(null, 960, 540).getWidth());
        Assert.assertEquals(540, NewsSheet.compose(android.graphics.Bitmap.createBitmap(90, 160, android.graphics.Bitmap.Config.ARGB_8888), 960, 540).getHeight());
    }

    @Test
    public void googleNewsHeadlinesLoseTheirPublisherAndKeepItAsTheSource() throws Exception {
        News.Story s = read("<item><title>Snow in Shimla - The Tribune</title><link>https://news.google.com/rss/articles/CB?oc=5</link><description>&lt;ol&gt;&lt;li&gt;other&lt;/li&gt;&lt;/ol&gt;</description>"
                + "<source url=\"https://t.com\">The Tribune</source></item>", "").get(0);
        Assert.assertEquals("Snow in Shimla", s.title);
        Assert.assertEquals("The Tribune", s.source);
        Assert.assertEquals("", s.summary);
        Assert.assertEquals("The Tribune", s.byline());
    }

    @Test
    public void theNewestAreToldOnceAndThoseWithAPictureFirst() throws Exception {
        long now = System.currentTimeMillis();
        StringBuilder b = new StringBuilder();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", java.util.Locale.ENGLISH);
        for (int i = 0; i < 14; i++) {
            b.append("<item><title>Story ").append(i % 12).append("</title><pubDate>").append(f.format(new java.util.Date(now - (14 - i) * 3_600_000L)))
                    .append("</pubDate>").append(i == 11 ? "" : "<enclosure url=\"https://a.b/" + i + ".jpg\" type=\"image/jpeg\"/>").append("</item>");
        }
        b.append("<item><title>Last week's</title><pubDate>").append(f.format(new java.util.Date(now - 8 * 86_400_000L))).append("</pubDate><enclosure url=\"https://a.b/o.jpg\" type=\"image/jpeg\"/></item>");
        List<News.Story> got = News.pick(read(b.toString(), "X"), now);
        Assert.assertEquals(News.KEEP, got.size());
        Assert.assertEquals("Story 10", got.get(0).title);
        for (int i = 1; i < got.size(); i++) {
            Assert.assertTrue(got.get(i).time <= got.get(i - 1).time);
            Assert.assertFalse(got.get(i).remote.isEmpty());
        }
    }

    @Test
    public void theStateIsThatOfTheNearestTownByTheName() throws Exception {
        JSONArray towns = new JSONArray("[{\"country_code\":\"IN\",\"admin1\":\"Bihar\",\"latitude\":25.2,\"longitude\":84.0},"
                + "{\"country_code\":\"PK\",\"admin1\":\"Punjab\",\"latitude\":26.9,\"longitude\":75.8},"
                + "{\"country_code\":\"IN\",\"admin1\":\"Maharashtra\",\"latitude\":19.9,\"longitude\":74.0}]");
        Assert.assertEquals("Maharashtra", News.state(towns, "IN", 19.1f, 73.5f));
        Assert.assertEquals("Bihar", News.state(towns, "IN", Float.NaN, Float.NaN));
        Assert.assertEquals("", News.state(towns, "FR", 1f, 1f));
    }

    @Test
    public void aChosenPlaceStaysChosenAndIsPerProfile() {
        Context c = RuntimeEnvironment.getApplication();
        SharedPreferences p = Prefs.of(c);
        Prefs.device(c).edit().putString("wx_city", "Jodhpur").putString("geo_country", "IN")
                .putString("news_place", "Jodhpur|IN").putString("news_state", "Rajasthan").apply();
        Assert.assertTrue(News.follows(c));
        Assert.assertEquals("Rajasthan", News.region(c));
        String here = News.key(c, false);
        p.edit().putString(News.COUNTRY, "IN").putString(News.REGION, News.WHOLE).apply();
        Assert.assertEquals("", News.region(c));
        Assert.assertNotEquals(here, News.key(c, false));
        p.edit().putString(News.COUNTRY, "DE").putString(News.REGION, "Bayern").apply();
        Assert.assertEquals("Bayern", News.name(c));
        // the TV moves: a state looked up for the old city isn't used for the new one
        p.edit().remove(News.COUNTRY).remove(News.REGION).apply();
        Prefs.device(c).edit().putString("wx_city", "Pune").apply();
        Assert.assertEquals("", News.region(c));
    }

    @Test
    public void theWidgetComesInEverySizeAndStandsWideAtFirst() {
        SharedPreferences p = Prefs.of(RuntimeEnvironment.getApplication());
        int id = HomeArrangement.widget("widget:news");
        Assert.assertEquals(HomeArrangement.DAILY_NEWS, id);
        Assert.assertEquals(HomeGrid.WIDE, HomeArrangement.spanOf(p, id));
        for (int span : new int[]{HomeGrid.SMALL, HomeGrid.WIDE, HomeGrid.LARGE}) {
            p.edit().putInt(Prefs.TILE_SPAN + "widget:news", span).apply();
            Assert.assertEquals(span, HomeArrangement.spanOf(p, id));
        }
    }

    @Test
    public void aMinuteOlderIsNotAnotherStory() {
        NewsTile a = new NewsTile("Goa", "Beach reopens", "X  ·  1 min ago", 0, 4, HomeGrid.WIDE, null),
                b = new NewsTile("Goa", "Beach reopens", "X  ·  2 min ago", 0, 4, HomeGrid.WIDE, null);
        Assert.assertFalse(a.sameAs(b));
        Assert.assertTrue(a.sameStory(b));
        Assert.assertFalse(a.sameStory(new NewsTile("Goa", "Rain", "", 1, 4, HomeGrid.WIDE, null)));
    }

    @Test
    public void anAddressTooLongForACodeBecomesASearch() {
        StringBuilder u = new StringBuilder("https://news.google.com/rss/articles/");
        for (int i = 0; i < 400; i++) u.append('A');
        Assert.assertNotNull(NewsSheet.code(new News.Story("Snow falls in Shimla again", "", "The Tribune", u.toString(), 0, "")));
        Assert.assertNull(NewsSheet.code(new News.Story("Snow", "", "", "", 0, "")));
    }

    @Test
    public void theLockScreenIsOffUntilAskedForAndReadsThePlaceOrTheCountry() {
        Context c = RuntimeEnvironment.getApplication();
        SharedPreferences p = Prefs.of(c);
        Assert.assertEquals("", LockNews.mode(c));
        p.edit().putString(News.COUNTRY, "IN").putString(News.REGION, "Goa").apply();
        Assert.assertArrayEquals(new String[]{"", LockNews.PLACE, LockNews.COUNTRY}, LockNews.modes(c));
        Assert.assertEquals("Goa", News.name(c, false));
        Assert.assertNotEquals(News.name(c, false), News.name(c, true));
        Assert.assertNotEquals(News.key(c, false), News.key(c, true));
        // the widget reads all of the country already: one place to choose, not the same one twice
        p.edit().putString(News.REGION, News.WHOLE).apply();
        Assert.assertArrayEquals(new String[]{"", LockNews.COUNTRY}, LockNews.modes(c));
        p.edit().putString(LockNews.MODE, LockNews.COUNTRY).apply();
        Assert.assertEquals(LockNews.COUNTRY, LockNews.mode(c));
    }

    @Test
    public void everyWidgetInTheGalleryHasItsSizesAndTheyAreAllThere() {
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int id : WidgetGallery.ORDER) {
            Assert.assertTrue(seen.add(id));
            Assert.assertTrue(WidgetGallery.spans(id).length >= 2);
            Assert.assertEquals(!HomeArrangement.isDaily(id), WidgetGallery.spans(id)[0] == WidgetGallery.TOP);
        }
        Assert.assertEquals(HomeArrangement.TOTAL_WIDGETS, seen.size());
    }

    @Test
    public void undoingAnAddedWidgetPutsTheHiddenOnesBackToo() {
        SharedPreferences p = Prefs.of(RuntimeEnvironment.getApplication());
        java.util.Set<String> hidden = new java.util.HashSet<>(java.util.Arrays.asList(HomeActivity.WIDGET_IDS[0], HomeActivity.WIDGET_IDS[2]));
        p.edit().putStringSet(Prefs.WIDGETS_HIDDEN, hidden).apply();
        HomeArrangement.Undo undo = HomeArrangement.undo(p, HomeArrangement.tagOf(0), Prefs.WIDGETS_HIDDEN);
        p.edit().putStringSet(Prefs.WIDGETS_HIDDEN, new java.util.HashSet<>()).putInt(HomeArrangement.posKeyOf(0), 3).apply();
        undo.changed();
        undo.restore();
        Assert.assertEquals(hidden, p.getStringSet(Prefs.WIDGETS_HIDDEN, null));
        Assert.assertFalse(p.contains(HomeArrangement.posKeyOf(0)));
    }
}

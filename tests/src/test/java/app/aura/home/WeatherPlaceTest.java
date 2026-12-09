package app.aura.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** The weather's city: three IP lookups vote, so one provider filing a TV under the wrong city can't move it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class WeatherPlaceTest {
    // what each service said for a Jio TV in Jodhpur reached over IPv6 (shortened to the fields read)
    private static final String GEOJS = "{\"city\":\"Jaipur\",\"region\":\"Rajasthan\",\"latitude\":\"26.9136\",\"longitude\":\"75.7858\",\"country_code\":\"IN\"}";
    private static final String IPWHO = "{\"success\":true,\"city\":\"Jodhpur\",\"latitude\":26.2684122,\"longitude\":73.0059396,\"country_code\":\"IN\"}";
    private static final String IPINFO = "{\"city\":\"Jodhpur\",\"region\":\"Rajasthan\",\"country\":\"IN\",\"loc\":\"26.2684,73.0059\"}";

    private static Weather.Place place(String json) throws Exception {
        return Weather.parsePlace(new JSONObject(json));
    }

    @Test
    public void eachServicesAnswerIsRead() throws Exception {
        Weather.Place g = place(GEOJS), w = place(IPWHO), i = place(IPINFO);
        assertEquals("Jaipur", g.city);
        assertEquals(75.7858, g.lon, 1e-4);
        assertEquals("IN", g.country);
        assertEquals("Jodhpur", w.city);
        assertEquals("IN", w.country);
        assertEquals(26.2684, i.lat, 1e-4);
        assertEquals(73.0059, i.lon, 1e-4);
        assertEquals("IN", i.country);
        // a refusal or an empty answer is no place at all, not 0,0 in the sea
        assertNull(place("{\"success\":false,\"message\":\"Reserved range\"}"));
        assertNull(place("{\"loc\":\"\"}"));
        assertNull(place("{\"latitude\":0,\"longitude\":0}"));
    }

    @Test
    public void twoAgreeingBeatTheOneThatIsOff() throws Exception {
        Weather.Place pick = Weather.agree(new Weather.Place[]{place(GEOJS), place(IPWHO), place(IPINFO)}, null);
        assertEquals("Jodhpur", pick.city);
        // and the TV that was put in Jaipur before moves too
        Weather.Place jaipur = place(GEOJS);
        assertEquals("Jodhpur", Weather.agree(new Weather.Place[]{place(GEOJS), place(IPWHO), place(IPINFO)}, jaipur).city);
    }

    @Test
    public void whenAllAgreeTheFirstAnswerIsKept() throws Exception {
        Weather.Place g = place("{\"city\":\"Jodhpur\",\"latitude\":\"26.2692\",\"longitude\":\"73.009\",\"country_code\":\"IN\"}");
        assertSame(g, Weather.agree(new Weather.Place[]{g, place(IPWHO), place(IPINFO)}, null));
    }

    @Test
    public void withNoTwoAgreeingTheTvStaysWhereItWas() throws Exception {
        Weather.Place delhi = new Weather.Place(28.61, 77.21, "Delhi", "IN");
        Weather.Place[] split = {place(GEOJS), delhi, place(IPINFO)};
        Weather.Place jodhpur = new Weather.Place(26.27, 73.01, "", "");
        assertEquals("Jodhpur", Weather.agree(split, jodhpur).city);
        // nowhere to stay: the first that answered, as before
        assertEquals("Jaipur", Weather.agree(split, null).city);
        // one answer alone still counts, none leaves the saved place alone
        assertEquals("Delhi", Weather.agree(new Weather.Place[]{null, delhi, null}, null).city);
        assertNull(Weather.agree(new Weather.Place[]{null, null, null}, jodhpur));
    }

    @Test
    public void sameTownIsWithinThirtyKm() throws Exception {
        assertTrue(Weather.km(place(IPWHO), place(IPINFO)) < 1);
        double jaipurToJodhpur = Weather.km(place(GEOJS), place(IPINFO));
        assertTrue("about 280 km, was " + jaipurToJodhpur, jaipurToJodhpur > 250 && jaipurToJodhpur < 310);
    }

    @Test
    public void aCityChosenByHandIsNeverLookedUpAgain() {
        Context c = RuntimeEnvironment.getApplication();
        SharedPreferences p = c.getSharedPreferences("aura", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        // chosen in Settings long ago, saved the old way: still left as it is (and the weather is fresh, so nothing is fetched)
        p.edit().putBoolean("geo_manual", true).putFloat("geo_lat", 26.27f).putFloat("geo_lon", 73.01f).putString("wx_city", "Jodhpur")
                .putLong("geo_at", 0).putLong("wx_at", now).putString("wx_json", "{}").putBoolean("wx_f", Weather.fahrenheit(c)).commit();
        assertFalse(Weather.refresh(c));
        assertEquals("Jodhpur", p.getString("wx_city", ""));
        assertEquals(26.27f, p.getFloat("geo_lat", 0), 1e-4);
        assertFalse(p.contains("geo_way"));
    }
}

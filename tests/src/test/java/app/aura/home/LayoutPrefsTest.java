package app.aura.home;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LayoutPrefsTest {
    @Test
    public void homeGlassDefaultsToDarkAndKeepsLightPerProfileAcrossLayouts() {
        Context c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        assertFalse(Prefs.lightHomeGlass(c));

        Prefs.set(c, Prefs.HOME_APPEARANCE, true);
        Prefs.switchLayout(c);
        assertTrue(Prefs.lightHomeGlass(c));

        Profiles.Profile other = Profiles.add(c, "Other");
        Profiles.use(c, other.id);
        assertFalse(Prefs.lightHomeGlass(c));

        Profiles.forget();
        Profiles.use(c, Profiles.MAIN);
        assertTrue(Prefs.lightHomeGlass(c));
    }

    @Test
    public void keepsIndependentAppearanceForEachLayoutAndProfile() {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "vivid").putString(Prefs.NAME_MODE, "hidden").apply();
        Prefs.switchLayout(c);
        assertTrue(Prefs.tvos(c));
        assertEquals("tvos", Prefs.tileStyle(c));
        assertEquals("tvos", Prefs.nameMode(c));

        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "midnight").putString(Prefs.NAME_MODE, "always").apply();
        Prefs.setLayout(c, "tvos");
        assertEquals("midnight", Prefs.tileStyle(c));
        Prefs.switchLayout(c);
        assertFalse(Prefs.tvos(c));
        assertEquals("vivid", Prefs.tileStyle(c));
        assertEquals("hidden", Prefs.nameMode(c));

        Profiles.Profile other = Profiles.add(c, "Other");
        Profiles.use(c, other.id);
        Prefs.setLayout(c, "tvos");
        assertEquals("tvos", Prefs.tileStyle(c));
        assertEquals("tvos", Prefs.nameMode(c));

        Profiles.use(c, Profiles.MAIN);
        Prefs.setLayout(c, "tvos");
        assertEquals("midnight", Prefs.tileStyle(c));
        assertEquals("always", Prefs.nameMode(c));
    }

    @Test
    public void remembersLegacyAppearanceOnFirstSwitch() {
        Context c = RuntimeEnvironment.getApplication();
        Prefs.of(c).edit().putBoolean(Prefs.GLASS_TILES, false).putBoolean(Prefs.NAMES_ALWAYS, true).apply();
        assertEquals("original", Prefs.tileStyle(c));
        assertEquals("always", Prefs.nameMode(c));

        Prefs.switchLayout(c);
        assertEquals("tvos", Prefs.tileStyle(c));
        assertEquals("tvos", Prefs.nameMode(c));
        assertFalse(Prefs.on(c, Prefs.NAMES_ALWAYS));

        Prefs.switchLayout(c);
        assertEquals("original", Prefs.tileStyle(c));
        assertEquals("always", Prefs.nameMode(c));
        assertTrue(Prefs.on(c, Prefs.NAMES_ALWAYS));
    }
}

package app.aura.home;

import android.app.Application;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

/** Issue #32: on a box whose density isn't a TV's usual one, Home fills the screen too. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = Application.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScreenFitTest {
    @Before
    public void fresh() {
        ReflectionHelpers.setStaticField(HomeActivity.class, "liveHome", null);
        Prefs.device(RuntimeEnvironment.getApplication()).edit().putBoolean("welcomed", true).putString("set_light", "on").commit();
    }

    @After
    public void usual() {
        RuntimeEnvironment.setQualifiers("w960dp-h540dp-land-television-xhdpi");
        Ui.init(RuntimeEnvironment.getApplication());
        ReflectionHelpers.setStaticField(HomeActivity.class, "liveHome", null);
    }

    private static int home(String screen) {
        RuntimeEnvironment.setQualifiers(screen);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        int w = Ui.screenWdp;
        ac.pause().stop().destroy();
        return w;
    }

    @Test
    public void homeFillsABoxAtAnotherDensity() {
        Assert.assertEquals(960, home("w1097dp-h617dp-land-television-280dpi"), 2);
        Assert.assertEquals(960, home("w1280dp-h720dp-land-television-hdpi"), 2);
    }

    @Test
    public void theUsualTvsAreLeftAlone() {
        for (String tv : new String[]{"w960dp-h540dp-land-television-xhdpi", "w962dp-h541dp-land-television-tvdpi",
                "w960dp-h540dp-land-television-xxxhdpi", "w800dp-h360dp-land-xhdpi", "w411dp-h800dp-port-xxhdpi"}) {
            RuntimeEnvironment.setQualifiers(tv);
            Assert.assertEquals(tv, 0, Ui.fitDpi(RuntimeEnvironment.getApplication()));
        }
    }
}

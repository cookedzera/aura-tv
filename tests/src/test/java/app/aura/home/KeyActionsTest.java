package app.aura.home;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 30, application = android.app.Application.class)
/** The remote's Skip button can be chosen in Settings, and the two lists there stay in step. */
public class KeyActionsTest {
    @Test
    public void everyActionHasItsName() throws Exception {
        java.lang.reflect.Field a = SettingsPanel.class.getDeclaredField("KEY_ACTIONS"), n = SettingsPanel.class.getDeclaredField("KEY_ACTION_NAMES");
        a.setAccessible(true);
        n.setAccessible(true);
        String[] actions = (String[]) a.get(null);
        assertTrue(actions.length == ((int[]) n.get(null)).length);
        assertTrue(java.util.Arrays.asList(actions).contains(HomeKeys.ACTION_SKIP));
    }
}

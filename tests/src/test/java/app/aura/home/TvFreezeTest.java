package app.aura.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ContentResolver;
import android.provider.Settings;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = Application.class)
public class TvFreezeTest {
    private final Application c = RuntimeEnvironment.getApplication();
    private final ContentResolver cr = c.getContentResolver();

    private void set(String wol, String wow) {
        Settings.Global.putString(cr, "network_wol", wol);
        Settings.Global.putString(cr, "network_wow", wow);
    }

    private String now() {
        return Settings.Global.getString(cr, "network_wol") + " " + Settings.Global.getString(cr, "network_wow");
    }

    @Test
    public void switchedOnAsAWordItIsWrittenAsTheSystemReadsIt() {
        set("true", "true");
        TvFreeze.mend(c);
        assertEquals("not without the permission", "true true", now());
        shadowOf(c).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        TvFreeze.mend(c);
        assertEquals("1 1", now());
        set("1", "true");
        TvFreeze.mend(c);
        assertEquals("1 1", now());
    }

    @Test
    public void switchedOffOrNotThereItIsLeftAlone() {
        shadowOf(c).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        TvFreeze.mend(c);
        assertNull(Settings.Global.getString(cr, "network_wol"));
        for (String[] v : new String[][]{{"true", "false"}, {"false", "true"}, {"0", "true"}}) {
            set(v[0], v[1]);
            TvFreeze.mend(c);
            assertEquals(v[0] + " " + v[1], now());
        }
    }
}

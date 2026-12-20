package app.aura.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.provider.Settings;
import android.view.View;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Method;

import static org.robolectric.Shadows.shadowOf;

/** Verifies MediaTek sound panel selection and safe fallback in {@link ControlCenter#openSound}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = AuraApp.class)
public class MediatekSoundTest {
    private static final String MTK_PKG = "com.mediatek.tv.settings";
    private static final String MTK_CLS = "com.mediatek.tv.settings.displayandsound.sound.SoundActivity";
    private Context c;
    private ShadowPackageManager spm;

    @Before
    public void setUp() {
        c = RuntimeEnvironment.getApplication();
        spm = shadowOf(c.getPackageManager());
    }

    private Intent invokeOpenSound() throws Exception {
        final Intent[] opened = new Intent[1];
        ControlCenter cc = new ControlCenter(c, null, new ControlCenter.Host() {
            @Override public Backdrop backdrop() { return null; }
            @Override public void closeCc(boolean focus) { }
            @Override public void hud(int icon, String text) { }
            @Override public void photoMode() { }
            @Override public void open(Intent intent, View from) { opened[0] = intent; }
            @Override public void guarded(Runnable then) { then.run(); }
            @Override public void recents() { }
            @Override public void nowPlaying() { }
            @Override public void quietScreen() { }
        });
        Method m = ControlCenter.class.getDeclaredMethod("openSound", View.class);
        m.setAccessible(true);
        m.invoke(cc, (View) null);
        return opened[0];
    }

    private void registerMtk(boolean exported, boolean enabled, String actPerm, String appPerm) {
        ApplicationInfo app = new ApplicationInfo();
        app.packageName = MTK_PKG;
        app.enabled = true;
        app.permission = appPerm;
        ActivityInfo ai = new ActivityInfo();
        ai.packageName = MTK_PKG;
        ai.name = MTK_CLS;
        ai.exported = exported;
        ai.enabled = enabled;
        ai.permission = actPerm;
        ai.applicationInfo = app;
        spm.addOrUpdateActivity(ai);
    }

    private void registerSoundSettings(boolean exported, String perm) {
        String pkg = "com.android.tv.settings";
        String cls = pkg + ".SoundSettingsActivity";
        ApplicationInfo app = new ApplicationInfo();
        app.packageName = pkg;
        app.enabled = true;
        ActivityInfo ai = new ActivityInfo();
        ai.packageName = pkg;
        ai.name = cls;
        ai.exported = exported;
        ai.enabled = true;
        ai.permission = perm;
        ai.applicationInfo = app;
        spm.addOrUpdateActivity(ai);
        IntentFilter f = new IntentFilter(Settings.ACTION_SOUND_SETTINGS);
        f.addCategory(Intent.CATEGORY_DEFAULT);
        spm.addIntentFilterForActivity(new ComponentName(pkg, cls), f);
    }

    @Test
    public void opensMediatekSoundPanelWhenExportedAndPermitted() throws Exception {
        registerMtk(true, true, null, null);
        registerSoundSettings(true, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertNotNull("should target MediaTek sound panel component", got.getComponent());
        Assert.assertEquals(MTK_PKG, got.getComponent().getPackageName());
        Assert.assertEquals(MTK_CLS, got.getComponent().getClassName());
    }

    @Test
    public void fallsBackToSoundSettingsWhenMediatekNotExported() throws Exception {
        registerMtk(false, true, null, null);
        registerSoundSettings(true, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertEquals(Settings.ACTION_SOUND_SETTINGS, got.getAction());
    }

    @Test
    public void fallsBackWhenMediatekActivityRequiresUnheldPermission() throws Exception {
        registerMtk(true, true, "com.mediatek.permission.TV_SOUND_SETTINGS", null);
        registerSoundSettings(true, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertEquals(Settings.ACTION_SOUND_SETTINGS, got.getAction());
    }

    @Test
    public void fallsBackWhenMediatekApplicationRequiresUnheldPermission() throws Exception {
        registerMtk(true, true, null, "com.mediatek.permission.SETTINGS_INTERNAL");
        registerSoundSettings(true, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertEquals(Settings.ACTION_SOUND_SETTINGS, got.getAction());
    }

    @Test
    public void fallsBackWhenMediatekDisabled() throws Exception {
        registerMtk(true, false, null, null);
        registerSoundSettings(true, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertEquals(Settings.ACTION_SOUND_SETTINGS, got.getAction());
    }

    @Test
    public void fallsBackToMainSettingsWhenNeitherSoundScreenIsOpen() throws Exception {
        registerMtk(false, true, null, null);
        registerSoundSettings(false, null);

        Intent got = invokeOpenSound();
        Assert.assertNotNull(got);
        Assert.assertEquals(Settings.ACTION_SETTINGS, got.getAction());
    }
}

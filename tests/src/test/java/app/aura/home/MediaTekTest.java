package app.aura.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;
import android.provider.Settings;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.Duration;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = Application.class)
public class MediaTekTest {
    private static final String[] SOUND = {"sound_advanced_dolby_ap", "sound_advanced_sound_mode",
            "sound_advanced_volume_leveler", "sound_advanced_dialogue_enhancer"};
    private final Application c = RuntimeEnvironment.getApplication();

    private void allow() {
        shadowOf(c).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    private void put(String k, int v) {
        Settings.Global.putInt(c.getContentResolver(), k, v);
    }

    private int get(String k) {
        return Settings.Global.getInt(c.getContentResolver(), k, -1);
    }

    private String sound() {
        StringBuilder b = new StringBuilder();
        for (String k : SOUND) b.append(get(k)).append(' ');
        return b.toString().trim();
    }

    private void sound(int... v) {
        for (int i = 0; i < v.length; i++) put(SOUND[i], v[i]);
    }

    private void later(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private void comesTo(int want) throws InterruptedException {
        for (int i = 0; i < 200 && get(MediaTek.PICTURE) != want; i++) Thread.sleep(10);
        assertEquals(want, get(MediaTek.PICTURE));
    }

    @After
    public void on() throws InterruptedException {
        MediaTek.dark(c, false);
        Thread.sleep(50);
    }

    @Test
    public void theLightGoesAfterTheWordsAndComesBack() throws InterruptedException {
        allow();
        put(MediaTek.PICTURE, 1);
        MediaTek.dark(c, true);
        later(2000);
        assertEquals("its words are read first", 1, get(MediaTek.PICTURE));
        later(1000);
        comesTo(0);
        MediaTek.dark(c, false);
        comesTo(1);
    }

    @Test
    public void endedAtOnceTheLightNeverGoes() throws InterruptedException {
        allow();
        put(MediaTek.PICTURE, 1);
        MediaTek.dark(c, true);
        later(1000);
        MediaTek.dark(c, false);
        later(5000);
        Thread.sleep(100);
        assertEquals(1, get(MediaTek.PICTURE));
    }

    @Test
    public void anAuraThatDiedInTheDarkBringsTheLightBack() {
        allow();
        put(MediaTek.PICTURE, 0);
        MediaTek.recover(c);
        assertEquals("switched off by someone else", 0, get(MediaTek.PICTURE));
        Prefs.device(c).edit().putBoolean("panel_dark", true).commit();
        MediaTek.recover(c);
        assertEquals(1, get(MediaTek.PICTURE));
        assertFalse(Prefs.device(c).getBoolean("panel_dark", true));
    }

    @Test
    public void aWatchIsKeptWhileItIsDarkAndACrashBringsTheLightBack() throws InterruptedException {
        allow();
        put(MediaTek.PICTURE, 1);
        android.app.AlarmManager am = (android.app.AlarmManager) c.getSystemService(android.content.Context.ALARM_SERVICE);
        MediaTek.dark(c, true);
        later(3000);
        comesTo(0);
        for (int i = 0; i < 2; i++) {
            org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm a = shadowOf(am).getNextScheduledAlarm();
            assertEquals(MediaTek.Look.class.getName(), shadowOf(a.operation).getSavedIntent().getComponent().getClassName());
            new MediaTek.Look().onReceive(c, null);
        }
        MediaTek.lightOn(c);
        assertEquals(1, get(MediaTek.PICTURE));
    }

    @Test
    public void otherTvsAreLeftAlone() throws InterruptedException {
        allow();
        MediaTek.dark(c, true);
        later(4000);
        Thread.sleep(100);
        assertEquals(-1, get(MediaTek.PICTURE));
        assertFalse(MediaTek.canNightSound(c));
        sound(0, 8, 0);
        assertFalse("one of the four isn't there", MediaTek.canNightSound(c));
        MediaTek.nightSound(c, true);
        assertEquals("0 8 0 -1", sound());
    }

    @Test
    public void nightSoundGoesBackToWhatItWas() {
        sound(0, 3, 0, 1);
        assertFalse("not without the permission", MediaTek.canNightSound(c));
        allow();
        assertTrue(MediaTek.canNightSound(c));
        MediaTek.nightSound(c, true);
        assertEquals("1 10 1 2", sound());
        assertTrue(MediaTek.nightSound(c));
        MediaTek.nightSound(c, true);
        MediaTek.nightSound(c, false);
        assertEquals("0 3 0 1", sound());
        assertFalse(MediaTek.nightSound(c));
    }

    @Test
    public void whatWasChangedInBetweenStays() {
        allow();
        sound(0, 8, 0, 0);
        MediaTek.nightSound(c, true);
        put(SOUND[3], 3);
        MediaTek.nightSound(c, false);
        assertEquals("0 8 0 3", sound());
        // switched on in the TV's own Settings, never here
        sound(1, 10, 1, 1);
        assertTrue(MediaTek.nightSound(c));
        MediaTek.nightSound(c, false);
        assertFalse(MediaTek.nightSound(c));
    }
}
